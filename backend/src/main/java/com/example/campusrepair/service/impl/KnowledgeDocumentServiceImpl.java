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

@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentServiceImpl implements KnowledgeDocumentService {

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

    @Override
    public KbDocument get(Long id) {
        return documentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在: " + id));
    }

    @Override
    public List<KbDocument> list(String status, Long categoryId) {
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        return documentRepository.findAllByOrderByIdDesc().stream()
                .filter(d -> normalized == null || normalized.equalsIgnoreCase(d.getDocumentStatus()))
                .filter(d -> categoryId == null || categoryId.equals(d.getCategoryId()))
                .toList();
    }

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

    private boolean hasActiveIngestionTask(Long documentId) {
        return !taskRepository.findByDocumentIdAndTaskStatusOrderByIdDesc(documentId, "WAITING").isEmpty()
                || !taskRepository.findByDocumentIdAndTaskStatusOrderByIdDesc(documentId, "PROCESSING").isEmpty();
    }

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

    private String modelVersion() {
        String name = embeddingModel == null || embeddingModel.isBlank() ? "embedding" : embeddingModel;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return name + "-" + embeddingDimension;
    }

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
