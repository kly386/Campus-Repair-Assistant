package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.service.DocumentChunkSearchService;
import com.example.campusrepair.service.rag.Bm25Scorer;
import com.example.campusrepair.service.rag.ChunkVectorStoreClient;
import com.example.campusrepair.service.rag.RetrievedDoc;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 文档分块检索实现。
 *
 * <p>三条通道共享同一套可见性口径：
 * 文档 PUBLISHED + currentVersionFlag=true，分块 ACTIVE + APPROVED + 版本与文档一致。
 * Chroma 命中的 chunkId 不回表就不可信，因此向量通道必须回查 MySQL 再输出。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentChunkSearchServiceImpl implements DocumentChunkSearchService {

    private static final String DOC_PUBLISHED = "PUBLISHED";
    private static final String CHUNK_ACTIVE = "ACTIVE";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String INDEX_READY = "READY";
    private static final String INDEX_SKIPPED = "SKIPPED";

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final ChunkVectorStoreClient chunkVectorStoreClient;

    @Override
    public boolean vectorChannelAvailable() {
        return chunkVectorStoreClient != null && chunkVectorStoreClient.enabled();
    }

    @Override
    public List<RetrievedDoc> vectorSearch(float[] embedding, int topK) {
        if (embedding == null || embedding.length == 0 || !vectorChannelAvailable()) {
            return List.of();
        }
        if (!chunkVectorStoreClient.ensureCollection()) {
            log.warn("文档分块向量集合不可用，跳过文档向量召回");
            return List.of();
        }
        List<ChunkVectorStoreClient.QueryHit> hits = chunkVectorStoreClient.query(embedding, Math.max(1, topK));
        if (hits.isEmpty()) {
            return List.of();
        }
        // 同一 chunk 可能残留多个模型版本向量，按 chunkId 取最高分
        Map<Long, ChunkVectorStoreClient.QueryHit> bestHitByChunk = new LinkedHashMap<>();
        for (ChunkVectorStoreClient.QueryHit hit : hits) {
            if (hit.chunkId() == null) {
                continue;
            }
            bestHitByChunk.merge(hit.chunkId(), hit,
                    (a, b) -> a.score() >= b.score() ? a : b);
        }
        Map<Long, VisibleChunk> visible = loadVisibleChunks(bestHitByChunk.keySet());
        List<RetrievedDoc> docs = new ArrayList<>();
        for (ChunkVectorStoreClient.QueryHit hit : bestHitByChunk.values()) {
            VisibleChunk visibleChunk = visible.get(hit.chunkId());
            if (visibleChunk == null) {
                // 已停用 / 已删除 / 非当前版本 / 未审核 / 索引未就绪：Chroma 有残影也不召回
                continue;
            }
            if (!matchesVectorId(visibleChunk.chunk, hit)) {
                continue;
            }
            docs.add(toDoc(visibleChunk, "CHROMA", hit.score(), hit.score()));
        }
        docs.sort(Comparator.comparingDouble(RetrievedDoc::getScore).reversed());
        return docs;
    }

    private boolean matchesVectorId(KbDocumentChunk chunk, ChunkVectorStoreClient.QueryHit hit) {
        if (hit.vectorId() == null || hit.vectorId().isBlank()) {
            return true;
        }
        if (chunk.getVectorId() == null || chunk.getVectorId().isBlank()) {
            return true;
        }
        return chunk.getVectorId().equals(hit.vectorId());
    }

    @Override
    public List<RetrievedDoc> bm25Search(String query, int topK) {
        List<VisibleChunk> visible = loadAllVisibleChunks();
        if (visible.isEmpty()) {
            return List.of();
        }
        // 标题/章节参与 BM25：文档里“3.3 室内机漏水”这类标题往往比正文更先对题
        List<String> texts = visible.stream().map(this::bm25TextOf).toList();
        double[] scores = Bm25Scorer.score(query, texts);
        List<RetrievedDoc> docs = new ArrayList<>();
        for (int i = 0; i < visible.size(); i++) {
            if (scores[i] > 0) {
                docs.add(toDoc(visible.get(i), "BM25", scores[i], null));
            }
        }
        docs.sort(Comparator.comparingDouble(RetrievedDoc::getScore).reversed());
        return docs.stream().limit(Math.max(1, topK)).toList();
    }

    @Override
    public List<RetrievedDoc> likeSearch(String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<VisibleChunk> visible = loadAllVisibleChunks();
        if (visible.isEmpty()) {
            return List.of();
        }
        String needle = query.strip().toLowerCase(Locale.ROOT);
        Set<String> queryTokens = Bm25Scorer.tokenize(query).stream().collect(Collectors.toSet());
        List<RetrievedDoc> docs = new ArrayList<>();
        for (VisibleChunk chunk : visible) {
            String fullText = bm25TextOf(chunk).toLowerCase(Locale.ROOT);
            String content = fullText;
            double score;
            if (content.contains(needle)) {
                score = 2.0;
            } else {
                long matched = Bm25Scorer.tokenize(fullText).stream()
                        .filter(queryTokens::contains)
                        .distinct()
                        .count();
                if (matched < 2) {
                    continue;
                }
                score = matched;
            }
            docs.add(toDoc(chunk, "LIKE", score, null));
        }
        docs.sort(Comparator.comparingDouble(RetrievedDoc::getScore).reversed());
        return docs.stream().limit(Math.max(1, topK)).toList();
    }

    // -------------------------------------------------------------- 内部实现

    /** 按指定 chunkId 回查可见分块（Chroma 召回后的强制过滤） */
    private Map<Long, VisibleChunk> loadVisibleChunks(Set<Long> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return Map.of();
        }
        List<KbDocumentChunk> chunks = chunkRepository.findByIdInAndChunkStatusAndReviewStatus(
                chunkIds, CHUNK_ACTIVE, REVIEW_APPROVED);
        if (chunks.isEmpty()) {
            return Map.of();
        }
        Set<Long> documentIds = chunks.stream()
                .map(KbDocumentChunk::getDocumentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, KbDocument> documents = documentRepository.findAllById(documentIds).stream()
                .filter(this::isVisibleDocument)
                .collect(Collectors.toMap(KbDocument::getId, doc -> doc));

        Map<Long, VisibleChunk> visible = new HashMap<>();
        for (KbDocumentChunk chunk : chunks) {
            KbDocument document = documents.get(chunk.getDocumentId());
            if (document == null || !sameVersion(document, chunk) || !indexReady(chunk)) {
                continue;
            }
            visible.put(chunk.getId(), new VisibleChunk(document, chunk, contentOf(chunk)));
        }
        return visible;
    }

    /** 加载所有可见分块（BM25 / LIKE 用） */
    private List<VisibleChunk> loadAllVisibleChunks() {
        List<KbDocument> documents = documentRepository
                .findByDocumentStatusAndCurrentVersionFlagTrueOrderByIdDesc(DOC_PUBLISHED)
                .stream()
                .filter(this::isVisibleDocument)
                .toList();
        if (documents.isEmpty()) {
            return List.of();
        }
        Map<Long, KbDocument> byId = documents.stream()
                .collect(Collectors.toMap(KbDocument::getId, doc -> doc));
        List<KbDocumentChunk> chunks = chunkRepository.findByDocumentIdInAndChunkStatusAndReviewStatus(
                byId.keySet(), CHUNK_ACTIVE, REVIEW_APPROVED);
        List<VisibleChunk> visible = new ArrayList<>();
        for (KbDocumentChunk chunk : chunks) {
            KbDocument document = byId.get(chunk.getDocumentId());
            if (document == null || !sameVersion(document, chunk) || !indexReady(chunk)) {
                continue;
            }
            visible.add(new VisibleChunk(document, chunk, contentOf(chunk)));
        }
        return visible;
    }

    private boolean isVisibleDocument(KbDocument document) {
        return document != null
                && DOC_PUBLISHED.equalsIgnoreCase(document.getDocumentStatus())
                && Boolean.TRUE.equals(document.getCurrentVersionFlag());
    }

    /** 旧版本分块即使残留 ACTIVE，也不能被当前文档召回；版本必须非空且严格相等 */
    private boolean sameVersion(KbDocument document, KbDocumentChunk chunk) {
        Integer documentVersion = document.getVersion();
        Integer chunkVersion = chunk.getDocumentVersion();
        return documentVersion != null && chunkVersion != null
                && documentVersion.equals(chunkVersion);
    }

    /** 任一索引通道处于 PENDING/FAILED 时不可检索（SKIPPED 表示通道未启用，可检索） */
    private boolean indexReady(KbDocumentChunk chunk) {
        return readyOrSkipped(chunk.getVectorIndexStatus())
                && readyOrSkipped(chunk.getBm25IndexStatus());
    }

    private boolean readyOrSkipped(String status) {
        if (status == null) {
            return false;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return INDEX_READY.equals(normalized) || INDEX_SKIPPED.equals(normalized);
    }

    private RetrievedDoc toDoc(VisibleChunk visibleChunk, String source, double score, Double similarity) {
        RetrievedDoc doc = RetrievedDoc.fromChunk(visibleChunk.document, visibleChunk.chunk);
        doc.setAnswer(visibleChunk.content);
        doc.setSource(source);
        doc.setScore(score);
        doc.setVectorSimilarity(similarity);
        return doc;
    }

    private String contentOf(KbDocumentChunk chunk) {
        String edited = chunk.getEditedContent();
        return edited != null && !edited.isBlank() ? edited : chunk.getChunkContent();
    }

    /** BM25 / LIKE 的匹配文本：章节标题 + 正文 */
    private String bm25TextOf(VisibleChunk chunk) {
        String section = chunk.chunk.getSectionTitle();
        if (section == null || section.isBlank()) {
            return chunk.content;
        }
        return section + " " + chunk.content;
    }

    private static final class VisibleChunk {
        private final KbDocument document;
        private final KbDocumentChunk chunk;
        private final String content;

        private VisibleChunk(KbDocument document, KbDocumentChunk chunk, String content) {
            this.document = document;
            this.chunk = chunk;
            this.content = content == null ? "" : content;
        }
    }
}
