package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.service.KnowledgeDocumentReviewService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 分块审核实现。
 *
 * <p>只有 CHUNKED / REVIEWING 状态的文档可审核；任何编辑都会重置分块索引状态并要求重新审核。
 * 文档级通过后置 INDEXING，等待索引服务写入向量与 BM25。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentReviewServiceImpl implements KnowledgeDocumentReviewService {

    private static final Set<String> REVIEWABLE_STATUSES = Set.of("CHUNKED", "REVIEWING");
    private static final String CHUNK_DELETED = "DELETED";
    private static final String CHUNK_ACTIVE = "ACTIVE";
    private static final String CHUNK_INACTIVE = "INACTIVE";
    private static final String REVIEW_PENDING = "PENDING";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String REVIEW_REJECTED = "REJECTED";
    private static final String INDEX_PENDING = "PENDING";

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;

    /**
     * 编辑分块内容：写入 edited_content 并重算 content_hash，review_status 回 PENDING
     * （编辑后必须重新审核），向量/BM25 索引状态一并重置 PENDING，分块恢复 ACTIVE。
     *
     * @param content 新内容，去首尾空白后不能为空（400）
     * @return 更新后的分块
     * @throws ResponseStatusException 404 不存在；409 状态不可审核或分块已删除；400 内容为空
     * 副作用：分块状态变更 + 文档推进为 REVIEWING（markReviewing）
     */
    @Override
    @Transactional
    public KbDocumentChunk updateChunk(Long documentId, Long chunkId, String content) {
        KbDocument document = reviewableDocument(documentId);
        KbDocumentChunk chunk = loadChunk(documentId, chunkId);
        requireNotDeleted(chunk);
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分块内容不能为空");
        }
        chunk.setEditedContent(content.strip());
        chunk.setContentHash(sha256(content.strip()));
        chunk.setReviewStatus(REVIEW_PENDING);
        chunk.setVectorIndexStatus(INDEX_PENDING);
        chunk.setBm25IndexStatus(INDEX_PENDING);
        chunk.setVectorIndexError(null);
        if (!CHUNK_ACTIVE.equals(chunk.getChunkStatus())) {
            chunk.setChunkStatus(CHUNK_ACTIVE);
        }
        KbDocumentChunk saved = chunkRepository.save(chunk);
        markReviewing(document);
        log.info("分块已编辑 documentId={} chunkId={}", documentId, chunkId);
        return saved;
    }

    /**
     * 删除分块：软删（chunk_status=DELETED + review_status=REJECTED），不物理删行，
     * 保证 chunk_index 稳定且后续文档级审核不会再把它算进可发布集合。
     *
     * @throws ResponseStatusException 404 不存在；409 状态不可审核
     * 副作用：文档推进为 REVIEWING
     */
    @Override
    @Transactional
    public void deleteChunk(Long documentId, Long chunkId) {
        KbDocument document = reviewableDocument(documentId);
        KbDocumentChunk chunk = loadChunk(documentId, chunkId);
        chunk.setChunkStatus(CHUNK_DELETED);
        chunk.setReviewStatus(REVIEW_REJECTED);
        chunkRepository.save(chunk);
        markReviewing(document);
        log.info("分块已删除 documentId={} chunkId={}", documentId, chunkId);
    }

    /**
     * 单块审核：approved 置 APPROVED+ACTIVE，否则 REJECTED+INACTIVE（不进入索引）。
     * 只改这一块并把文档推进为 REVIEWING，是否发布由 submitReview 文档级决定。
     *
     * @throws ResponseStatusException 404 不存在；409 状态不可审核或分块已删除
     */
    @Override
    @Transactional
    public void reviewChunk(Long documentId, Long chunkId, boolean approved) {
        KbDocument document = reviewableDocument(documentId);
        KbDocumentChunk chunk = loadChunk(documentId, chunkId);
        requireNotDeleted(chunk);
        chunk.setReviewStatus(approved ? REVIEW_APPROVED : REVIEW_REJECTED);
        chunk.setChunkStatus(approved ? CHUNK_ACTIVE : CHUNK_INACTIVE);
        chunkRepository.save(chunk);
        markReviewing(document);
    }

    /**
     * 文档级审核（发布闸口）。拒绝：全部非删除分块置 REJECTED+INACTIVE，文档 REJECTED。
     * 通过：PENDING 分块自动置 APPROVED+ACTIVE；已 APPROVED 且 ACTIVE 的分块把索引状态
     * 重置 PENDING（等待索引阶段重建向量/BM25）；没有可发布分块抛 409；否则文档置 INDEXING。
     * 注意：本方法不创建索引任务，索引幂等键由 DocumentIndexService.submitIndex 统一生成。
     *
     * @return 更新后的 kb_document（INDEXING 或 REJECTED）
     * @throws ResponseStatusException 404 不存在；409 状态不可审核或没有可发布分块
     * 副作用：批量改分块 + 文档状态，bump lock_version
     */
    @Override
    @Transactional
    public KbDocument submitReview(Long documentId, boolean approved) {
        KbDocument document = reviewableDocument(documentId);
        int version = document.getVersion() == null ? 1 : document.getVersion();
        List<KbDocumentChunk> chunks = chunkRepository
                .findByDocumentIdAndDocumentVersionAndChunkStatusNotOrderByChunkIndexAsc(
                        documentId, version, CHUNK_DELETED);

        if (!approved) {
            for (KbDocumentChunk chunk : chunks) {
                chunk.setReviewStatus(REVIEW_REJECTED);
                chunk.setChunkStatus(CHUNK_INACTIVE);
            }
            if (!chunks.isEmpty()) {
                chunkRepository.saveAll(chunks);
            }
            document.setDocumentStatus("REJECTED");
            touch(document);
            KbDocument saved = documentRepository.save(document);
            log.info("文档审核拒绝 documentId={}", documentId);
            return saved;
        }

        int approvedCount = 0;
        for (KbDocumentChunk chunk : chunks) {
            if (REVIEW_PENDING.equals(chunk.getReviewStatus())) {
                chunk.setReviewStatus(REVIEW_APPROVED);
                chunk.setChunkStatus(CHUNK_ACTIVE);
            }
            if (REVIEW_APPROVED.equals(chunk.getReviewStatus()) && CHUNK_ACTIVE.equals(chunk.getChunkStatus())) {
                chunk.setVectorIndexStatus(INDEX_PENDING);
                chunk.setBm25IndexStatus(INDEX_PENDING);
                chunk.setVectorIndexError(null);
                approvedCount++;
            }
        }
        if (approvedCount == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "没有可发布的分块，请先审核分块");
        }
        if (!chunks.isEmpty()) {
            chunkRepository.saveAll(chunks);
        }

        document.setDocumentStatus("INDEXING");
        document.setChunkCount(approvedCount);
        touch(document);
        KbDocument saved = documentRepository.save(document);

        // 索引任务统一由 DocumentIndexService.submitIndex 创建/复用，避免多处生成旧 key
        log.info("文档审核通过，等待索引 documentId={} chunks={}", documentId, approvedCount);
        return saved;
    }

    // -------------------------------------------------------------- 内部实现

    /** 审核前置校验：文档必须存在且处于可审核状态（仅 CHUNKED / REVIEWING），否则 404/409 */
    private KbDocument reviewableDocument(Long documentId) {
        KbDocument document = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在: " + documentId));
        String status = document.getDocumentStatus() == null
                ? "" : document.getDocumentStatus().toUpperCase(Locale.ROOT);
        if (!REVIEWABLE_STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态 " + status + " 不可审核，仅 CHUNKED / REVIEWING 可审核");
        }
        return document;
    }

    private KbDocumentChunk loadChunk(Long documentId, Long chunkId) {
        return chunkRepository.findByIdAndDocumentId(chunkId, documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "分块不存在或不属于该文档: " + chunkId));
    }

    private void requireNotDeleted(KbDocumentChunk chunk) {
        if (CHUNK_DELETED.equalsIgnoreCase(chunk.getChunkStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已删除的分块不可编辑或审核");
        }
    }

    /** 任一分块被编辑/删除/审核后，把文档从 CHUNKED 推进为 REVIEWING（已是则跳过） */
    private void markReviewing(KbDocument document) {
        if (!"REVIEWING".equalsIgnoreCase(document.getDocumentStatus())) {
            document.setDocumentStatus("REVIEWING");
            touch(document);
            documentRepository.save(document);
        }
    }

    /** bump lock_version：让并发的解析/索引写入能感知文档已被人工修改（乐观锁） */
    private void touch(KbDocument document) {
        document.setLockVersion(document.getLockVersion() == null ? 1 : document.getLockVersion() + 1);
    }

    /** 编辑内容的 SHA-256，写入 content_hash，供 IngestionTaskKeys.indexKey 计算索引幂等指纹 */
    private String sha256(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
