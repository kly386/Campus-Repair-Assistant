package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.MinioProperties;
import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbIngestionTask;
import com.example.campusrepair.entity.KbVectorCleanupTask;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.repository.KbIngestionTaskRepository;
import com.example.campusrepair.repository.KbVectorCleanupTaskRepository;
import com.example.campusrepair.service.KnowledgeDocumentService;
import com.example.campusrepair.service.VectorCleanupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 知识库文档上传与管理实现（入库管道第 1 步）。
 *
 * <p>负责文档生命周期：upload 校验格式/大小并按 SHA-256 去重，原件写 MinIO
 * （对象键 knowledge-docs/{userId}/{uuid}-{文件名}），落 kb_document（UPLOADED）并创建
 * WAITING/PARSE 的 kb_ingestion_task 交由解析阶段消费。
 * offline/enable/delete 在事务内行锁更新文档与分块：停用即时阻断检索并投递向量清理任务，
 * 启用要求清理完成且存在 APPROVED 分块后回到 INDEXING，删除先清向量与 MinIO 原子失败即回滚。
 * 业务失败一律抛 ResponseStatusException（400/404/409/503），不自动重试，由调用方或后台任务兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentServiceImpl implements KnowledgeDocumentService {

    /** 允许上传的扩展名：与 DocumentParserService 支持的格式保持一致 */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "docx", "txt");
    private static final long MAX_FILE_SIZE = 50L * 1024 * 1024;
    private static final String STATUS_FAILED = "FAILED";
    private static final String STATUS_REJECTED = "REJECTED";

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final KbIngestionTaskRepository taskRepository;
    private final KbVectorCleanupTaskRepository cleanupTaskRepository;
    private final MinioProperties minioProperties;
    private final ObjectProvider<S3Client> s3ClientProvider;
    private final VectorCleanupService vectorCleanupService;

    @Value("${siliconflow.embedding.model:BAAI/bge-m3}")
    private String embeddingModel;

    @Value("${app.chroma.dimension:1024}")
    private int embeddingDimension;

    /**
     * 上传文档：登录校验 → 格式/大小校验 → SHA-256 去重 → 写 MinIO → 建文档与解析任务。
     *
     * <p>去重按“血缘”判断：同哈希的旧文档只要存在非 FAILED/REJECTED 状态即拒绝（409），
     * 允许对失败/被拒的同文件重新上传。
     *
     * @param userId 上传用户，null 抛 401
     * @param file 原始文件，经 FileSecurityValidator 校验文件名
     * @param categoryId 可选分类
     * @return 新建的 kb_document（UPLOADED、version=1、current_version_flag=false）
     * @throws ResponseStatusException 400 校验/读取失败；409 重复文件；503 MinIO 未配置；500 写入失败
     * 副作用：写 MinIO、插入 kb_document 与 WAITING 的 kb_ingestion_task（不在此触发解析）
     */
    @Override
    @Transactional
    public KbDocument upload(Long userId, MultipartFile file, Long categoryId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        String original = com.example.campusrepair.security.FileSecurityValidator.validate(file);
        String extension = extensionOf(original);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持 PDF、DOCX、TXT 格式");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件大小不能超过 50MB");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "读取上传文件失败");
        }

        String hash = sha256(bytes);
        List<KbDocument> lineage = documentRepository.findByFileHashOrderByIdDesc(hash);
        if (lineage == null || lineage.isEmpty()) {
            // 兼容旧查询 stub / 历史数据：未按血缘查出时再查当前版本
            lineage = documentRepository.findFirstByFileHashAndCurrentVersionFlagTrue(hash)
                    .map(List::of).orElse(List.of());
        }
        for (KbDocument existing : lineage) {
            if (existing == null) {
                continue;
            }
            String existingStatus = existing.getDocumentStatus() == null
                    ? "" : existing.getDocumentStatus().toUpperCase(Locale.ROOT);
            if (!STATUS_FAILED.equals(existingStatus) && !STATUS_REJECTED.equals(existingStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "相同文件已存在（documentId=" + existing.getId() + "）");
            }
        }

        String objectKey = storeToMinio(userId, original, file.getContentType(), bytes);

        KbDocument document = new KbDocument();
        document.setDocumentName(original);
        document.setFileType(extension);
        document.setFilePath(objectKey);
        document.setFileHash(hash);
        document.setCategoryId(categoryId);
        document.setUploadUserId(userId);
        document.setDocumentStatus("UPLOADED");
        document.setVersion(1);
        document.setModelVersion(modelVersion());
        document.setChunkCount(0);
        // 仅发布事务可置 true；上传/审核阶段均保持非当前版本
        document.setCurrentVersionFlag(false);
        document.setLockVersion(0);
        KbDocument saved = documentRepository.save(document);

        // 预建解析任务：状态 WAITING/阶段 PARSE，等待 submitParse 抢占后转 PROCESSING
        KbIngestionTask task = new KbIngestionTask();
        task.setDocumentId(saved.getId());
        task.setTaskStatus("WAITING");
        task.setStage("PARSE");
        task.setProgress(0);
        task.setTotalChunks(0);
        task.setProcessedChunks(0);
        task.setRetryCount(0);
        task.setMaxRetry(3);
        task.setIdempotencyKey(IngestionTaskKeys.parseKey(saved.getId(), saved.getVersion()));
        taskRepository.save(task);

        log.info("文档上传成功 documentId={} name={} size={} user={}",
                saved.getId(), original, file.getSize(), userId);
        return saved;
    }

    /**
     * 文档详情：按 id 查 kb_document。
     *
     * @throws ResponseStatusException 404 文档不存在
     */
    @Override
    public KbDocument get(Long id) {
        return documentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在: " + id));
    }

    /**
     * 文档列表：全量倒序查询后在内存中按状态/分类过滤（课程项目数据量小，不走分页）。
     *
     * @param status 可空，空白视为不过滤；非空统一转大写比较
     * @param categoryId 可空
     */
    @Override
    public List<KbDocument> list(String status, Long categoryId) {
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        return documentRepository.findAllByOrderByIdDesc().stream()
                .filter(d -> normalized == null || normalized.equalsIgnoreCase(d.getDocumentStatus()))
                .filter(d -> categoryId == null || categoryId.equals(d.getCategoryId()))
                .toList();
    }

    /**
     * 停用文档：文档置 OFFLINE 并 bump lock_version，全部分块置 INACTIVE 使检索立即不可见。
     * 已是 OFFLINE 时幂等返回。随后投递向量清理任务（kb_vector_cleanup_task）异步删 Chroma 派生向量，
     * 本方法不直接操作 Chroma，保证 MySQL 与向量的最终一致。
     *
     * @throws ResponseStatusException 404 文档不存在
     */
    @Override
    @Transactional
    public void offline(Long id) {
        KbDocument document = documentRepository.findByIdForUpdate(id).orElseGet(() -> get(id));
        if ("OFFLINE".equalsIgnoreCase(document.getDocumentStatus())) {
            return;
        }
        document.setDocumentStatus("OFFLINE");
        document.setCurrentVersionFlag(false);
        document.setLockVersion(document.getLockVersion() == null ? 1 : document.getLockVersion() + 1);
        documentRepository.save(document);

        List<KbDocumentChunk> chunks = chunkRepository.findByDocumentIdOrderByChunkIndexAsc(id);
        for (KbDocumentChunk chunk : chunks) {
            chunk.setChunkStatus("INACTIVE");
        }
        if (!chunks.isEmpty()) {
            chunkRepository.saveAll(chunks);
        }
        // 立即以 MySQL 状态阻止检索；Chroma 删除交给可重试清理任务
        if (vectorCleanupService != null) {
            vectorCleanupService.enqueueOfflineCleanup(id);
        }
        log.info("文档已停用 documentId={} chunks={}", id, chunks.size());
    }

    /**
     * 重新启用已停用文档，重新进入索引流程。依次校验：
     * ① 仅 OFFLINE 可启用；② 同哈希血缘中不存在更高版本的已发布文档（防旧版本覆盖新版本）；
     * ③ 无 WAITING/PROCESSING 的解析任务；④ 停用时的向量清理任务全部完成（FAILED 的先补偿重试）；
     * ⑤ 当前版本存在至少一个 APPROVED 分块。
     * 通过后 APPROVED 分块置 ACTIVE 且向量/BM25 索引状态重置 PENDING，文档置 INDEXING 等待索引阶段重建向量。
     *
     * @return 更新后的 kb_document（INDEXING）
     * @throws ResponseStatusException 404 不存在；409 任一校验不通过（消息说明原因）
     * 副作用：批量改分块与文档状态，bump lock_version；current_version_flag 仍为 false，发布后才置 true
     */
    @Override
    @Transactional
    public KbDocument enable(Long id) {
        KbDocument document = documentRepository.findByIdForUpdate(id).orElseGet(() -> get(id));
        if (!"OFFLINE".equalsIgnoreCase(document.getDocumentStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只有已停用的文档可以启用");
        }
        List<KbDocument> lineage = documentRepository.findByFileHashForUpdate(document.getFileHash());
        boolean newerCurrentVersionExists = lineage.stream()
                .filter(other -> !id.equals(other.getId()))
                .anyMatch(other -> Boolean.TRUE.equals(other.getCurrentVersionFlag())
                        && "PUBLISHED".equalsIgnoreCase(other.getDocumentStatus())
                        && (other.getVersion() == null ? 1 : other.getVersion())
                        > (document.getVersion() == null ? 1 : document.getVersion()));
        if (newerCurrentVersionExists) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "存在更新的已发布版本，不能启用较旧版本");
        }
        if (hasActiveIngestionTask(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "文档仍有解析或索引任务运行中，请稍后重试");
        }

        // 先补偿重试失败的清理任务；只要还有未完成（WAITING/PROCESSING/FAILED）的清理就拒绝启用
        List<KbVectorCleanupTask> pendingCleanup = cleanupTaskRepository
                .findByDocumentIdAndTaskStatusOrderByIdAsc(id, "FAILED");
        if (!pendingCleanup.isEmpty()) {
            vectorCleanupService.enqueueOfflineCleanup(id);
            vectorCleanupService.processPendingForDocument(id);
        }
        if (cleanupTaskRepository.findByDocumentIdAndTaskStatusOrderByIdAsc(id, "WAITING").size() > 0
                || cleanupTaskRepository.findByDocumentIdAndTaskStatusOrderByIdAsc(id, "PROCESSING").size() > 0
                || cleanupTaskRepository.findByDocumentIdAndTaskStatusOrderByIdAsc(id, "FAILED").size() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "停用时的向量清理尚未完成，清理成功后才能启用");
        }

        int version = document.getVersion() == null ? 1 : document.getVersion();
        List<KbDocumentChunk> chunks = chunkRepository
                .findByDocumentIdAndDocumentVersionAndChunkStatusNotOrderByChunkIndexAsc(
                        id, version, "DELETED");
        List<KbDocumentChunk> approved = chunks.stream()
                .filter(chunk -> "APPROVED".equalsIgnoreCase(chunk.getReviewStatus()))
                .toList();
        if (approved.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "没有已审核通过的分块，无法启用文档");
        }
        for (KbDocumentChunk chunk : chunks) {
            if ("APPROVED".equalsIgnoreCase(chunk.getReviewStatus())) {
                chunk.setChunkStatus("ACTIVE");
                chunk.setVectorIndexStatus("PENDING");
                chunk.setBm25IndexStatus("PENDING");
                chunk.setVectorIndexError(null);
            } else {
                chunk.setChunkStatus("INACTIVE");
            }
        }
        chunkRepository.saveAll(chunks);
        document.setDocumentStatus("INDEXING");
        document.setCurrentVersionFlag(false);
        document.setChunkCount(approved.size());
        document.setLockVersion(document.getLockVersion() == null ? 1 : document.getLockVersion() + 1);
        return documentRepository.save(document);
    }

    /**
     * 永久删除已停用文档：先清派生向量，再删 MinIO 原始文件，最后级联删本地记录。
     * 任一步失败即抛 503 并保留文档记录（事务回滚），可修复环境后重试；仅 OFFLINE 可删，
     * 且不允许存在 WAITING/PROCESSING 的解析或清理任务，避免删到一半被后台任务改写。
     *
     * @throws ResponseStatusException 409 未停用或有任务运行中；503 MinIO/向量清理失败
     * 副作用：删 kb_document_chunk、kb_ingestion_task、kb_vector_cleanup_task、kb_document 及 MinIO 对象
     */
    @Override
    @Transactional
    public void delete(Long id) {
        KbDocument document = documentRepository.findByIdForUpdate(id).orElseGet(() -> get(id));
        if (!"OFFLINE".equalsIgnoreCase(document.getDocumentStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "请先停用文档，再执行永久删除");
        }
        if (hasActiveIngestionTask(id)
                || !cleanupTaskRepository.findByDocumentIdAndTaskStatusOrderByIdAsc(id, "PROCESSING").isEmpty()
                || !cleanupTaskRepository.findByDocumentIdAndTaskStatusOrderByIdAsc(id, "WAITING").isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "文档仍有后台任务运行中，请稍后重试删除");
        }

        try {
            vectorCleanupService.purgeDocumentVectors(document);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage(), e);
        }
        S3Client s3 = s3ClientProvider.getIfAvailable();
        if (s3 == null || !minioProperties.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "MinIO 未配置，无法安全删除原始文档");
        }
        try {
            s3.deleteObject(DeleteObjectRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(document.getFilePath())
                    .build());
        } catch (Exception e) {
            log.warn("文档原始文件删除失败 documentId={} key={}: {}",
                    id, document.getFilePath(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "原始文件删除失败，文档记录已保留，请稍后重试", e);
        }

        chunkRepository.deleteAll(chunkRepository.findByDocumentIdOrderByChunkIndexAsc(id));
        taskRepository.deleteByDocumentId(id);
        cleanupTaskRepository.deleteByDocumentId(id);
        documentRepository.delete(document);
        log.info("文档已永久删除 documentId={}", id);
    }

    /** 是否存在未终结的入库任务（WAITING/PROCESSING），用于启用/删除前的并发保护 */
    private boolean hasActiveIngestionTask(Long documentId) {
        return !taskRepository.findByDocumentIdAndTaskStatusOrderByIdDesc(documentId, "WAITING").isEmpty()
                || !taskRepository.findByDocumentIdAndTaskStatusOrderByIdDesc(documentId, "PROCESSING").isEmpty();
    }

    /**
     * 原件写 MinIO：对象键为 knowledge-docs/{userId}/{uuid}-{净化后的文件名}（UUID 保证唯一，
     * 文件名仅保留字母数字与 ._- 防路径穿越）。MinIO 未配置或写入失败抛 5xx，事务随之回滚。
     *
     * @return 对象键，写入 kb_document.file_path 供后续解析下载
     */
    private String storeToMinio(Long userId, String original, String contentType, byte[] bytes) {
        S3Client s3 = s3ClientProvider.getIfAvailable();
        if (s3 == null || !minioProperties.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "未配置 MinIO，无法保存文档");
        }
        String safeName = original.replaceAll("[^a-zA-Z0-9._-]", "_");
        String key = "knowledge-docs/" + userId + "/" + UUID.randomUUID() + "-" + safeName;
        try {
            s3.putObject(PutObjectRequest.builder()
                            .bucket(minioProperties.getBucket())
                            .key(key)
                            .contentType(contentType)
                            .build(),
                    RequestBody.fromBytes(bytes));
            return key;
        } catch (Exception e) {
            log.warn("文档写入 MinIO 失败 key={}: {}", key, e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "保存文档失败: " + e.getMessage());
        }
    }

    private String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 计算 embedding 模型版本标识（模型名 + 维度），随文档记录用于向量兼容性判断 */
    private String modelVersion() {
        String name = embeddingModel == null || embeddingModel.isBlank() ? "embedding" : embeddingModel;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return name + "-" + embeddingDimension;
    }

    /** 文件字节的 SHA-256 十六进制摘要，作为上传去重与血缘查询的依据 */
    private String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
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
