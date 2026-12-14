package com.example.campusrepair.service;

import com.example.campusrepair.entity.AiAttachment;
import com.example.campusrepair.repository.AiAttachmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiAttachmentService {
    private final AiAttachmentRepository attachmentRepository;
    private final com.example.campusrepair.config.MinioProperties minioProperties;
    private final ObjectProvider<S3Client> s3ClientProvider;
    private final ObjectProvider<S3Presigner> s3PresignerProvider;

    public AiAttachment upload(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("上传文件不能为空");
        S3Client s3 = s3ClientProvider.getIfAvailable();
        if (s3 == null || !minioProperties.isReady()) {
            throw new IllegalStateException("未配置 MinIO，无法上传附件");
        }
        String original = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String safeName = original.replaceAll("[^a-zA-Z0-9._-]", "_");
        String key = "ai-chat/" + userId + "/" + UUID.randomUUID() + "-" + safeName;
        try {
            s3.putObject(PutObjectRequest.builder()
                            .bucket(minioProperties.getBucket())
                            .key(key)
                            .contentType(file.getContentType())
                            .build(),
                    RequestBody.fromBytes(file.getBytes()));
        } catch (Exception e) {
            throw new RuntimeException("上传附件失败: " + e.getMessage(), e);
        }
        AiAttachment a = new AiAttachment();
        a.setUserId(userId);
        a.setStorageKey(key);
        a.setOriginalFilename(original);
        a.setMimeType(file.getContentType());
        a.setFileSize(file.getSize());
        a.setMediaType(detectMediaType(file.getContentType()));
        a.setStatus("ACTIVE");
        a.setGmtCreate(LocalDateTime.now());
        a.setGmtModified(LocalDateTime.now());
        return attachmentRepository.save(a);
    }

    public Map<String, String> getSignedUrl(Long userId, Long attachmentId) {
        AiAttachment a = attachmentRepository.findById(attachmentId).orElse(null);
        if (a == null || a.getUserId() == null || !a.getUserId().equals(userId)) {
            throw new IllegalArgumentException("附件不存在或无权访问");
        }
        S3Presigner presigner = s3PresignerProvider.getIfAvailable();
        if (presigner == null || !minioProperties.isReady()) {
            throw new IllegalStateException("未配置 MinIO，无法生成附件链接");
        }
        long expire = minioProperties.getUrlExpireSeconds() > 0 ? minioProperties.getUrlExpireSeconds() : 1800;
        String url = presigner.presignGetObject(GetObjectPresignRequest.builder()
                        .signatureDuration(Duration.ofSeconds(expire))
                        .getObjectRequest(GetObjectRequest.builder()
                                .bucket(minioProperties.getBucket())
                                .key(a.getStorageKey())
                                .build())
                        .build())
                .url().toString();
        return Map.of("url", url, "filename", a.getOriginalFilename() == null ? "file" : a.getOriginalFilename());
    }

    public void delete(Long userId, Long attachmentId) {
        AiAttachment a = getOwnedAttachment(userId, attachmentId);
        a.setStatus("DELETED");
        a.setDeletedAt(LocalDateTime.now());
        a.setGmtModified(LocalDateTime.now());
        attachmentRepository.save(a);
    }

    public AiAttachment getOwnedAttachment(Long userId, Long attachmentId) {
        AiAttachment a = attachmentRepository.findById(attachmentId).orElse(null);
        if (a == null || a.getUserId() == null || !a.getUserId().equals(userId)) {
            throw new IllegalArgumentException("附件不存在或无权访问");
        }
        return a;
    }

    public byte[] getObjectBytes(Long userId, Long attachmentId) {
        AiAttachment a = getOwnedAttachment(userId, attachmentId);
        S3Client s3 = s3ClientProvider.getIfAvailable();
        if (s3 == null || !minioProperties.isReady()) {
            throw new IllegalStateException("未配置 MinIO，无法读取附件");
        }
        try (var resp = s3.getObject(GetObjectRequest.builder()
                .bucket(minioProperties.getBucket())
                .key(a.getStorageKey())
                .build())) {
            return resp.readAllBytes();
        } catch (Exception e) {
            throw new RuntimeException("读取附件失败: " + e.getMessage(), e);
        }
    }

    private String detectMediaType(String mime) {
        if (mime == null) return "FILE";
        String m = mime.toLowerCase();
        if (m.startsWith("image/")) return "IMAGE";
        if (m.startsWith("audio/")) return "AUDIO";
        if (m.startsWith("video/")) return "VIDEO";
        return "FILE";
    }
}
