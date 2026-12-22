package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.MinioProperties;
import com.example.campusrepair.datasource.Slave;
import com.example.campusrepair.entity.FileObject;
import com.example.campusrepair.repository.FileObjectRepository;
import com.example.campusrepair.security.FileAccessGuard;
import com.example.campusrepair.service.FileStorageService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件存储服务实现（MinIO 版 = S3 兼容协议，AWS S3 SDK v2 客户端）
 *
 * @Description 大文件分片上传使用 S3 原生 Multipart Upload：
 *              CreateMultipartUpload / UploadPart / ListParts / CompleteMultipartUpload，
 *              后端接收"一支分片"就立刻转发 MinIO，内存占用恒定为单分片大小。
 *              小文件批量上传则把 N 个对象一次 putObject 后做批量元数据落库。
 *              与原 OSS 版的差异：分片会话以 file_object 表为权威存放
 *              （init 即落一行 file_type='multipart' / file_size 为空的记录），
 *              内存 Map 仅作加速缓存——双 Tomcat 集群/进程重启不再丢会话。
 * @Author fastwind-1000
 * @Date 2026-10-31
 * @Version 1.0
 */
@Slf4j
@Service
public class MinioFileStorageServiceImpl implements FileStorageService {

    private static final long MAX_CHUNK_SIZE = 10L * 1024 * 1024; // 单分片上限 10MB（演示收紧）
    private static final int MAX_PART_NUMBER = 10000;             // S3 协议：分片编号 1~10000
    private static final String TYPE_SMALL = "small";
    private static final String TYPE_MULTIPART = "multipart";
    /** 秒传产生的新元数据：复用已有 objectKey，不重复占用存储 */
    private static final String TYPE_INSTANT = "instant";

    private final MinioProperties minioProperties;
    private final FileObjectRepository fileObjectRepository;
    private final JdbcTemplate jdbcTemplate;
    private final FileAccessGuard fileAccessGuard;

    /** 客户端可选注入：容器未运行/配置缺失时为 null，接口层给出明确提示而不是启动失败 */
    @Autowired(required = false)
    private S3Client s3Client;

    @Autowired(required = false)
    private S3Presigner s3Presigner;

    /** 会话缓存：uploadId -> objectKey。只是 file_object 表的前置缓存，重启/切实例可从库恢复 */
    private final Map<String, String> multipartSessions = new ConcurrentHashMap<>();

    /** 桶自检标记：进程内只做一次（HeadBucket），组员新机器上桶不存在时自动创建 */
    private volatile boolean bucketChecked = false;

    public MinioFileStorageServiceImpl(MinioProperties minioProperties,
                                       FileObjectRepository fileObjectRepository,
                                       JdbcTemplate jdbcTemplate,
                                       FileAccessGuard fileAccessGuard) {
        this.minioProperties = minioProperties;
        this.fileObjectRepository = fileObjectRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.fileAccessGuard = fileAccessGuard;
    }

    /** ============================== 小文件：批量上传 ============================== */

    @Override
    public FileObject uploadSmall(MultipartFile file, Long orderId) {
        return uploadSmallBatch(List.of(file), orderId).get(0);
    }

    @Override
    public List<FileObject> uploadSmallBatch(List<MultipartFile> files, Long orderId) {
        requireMinioReady();
        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未收到任何文件");
        }
        // 1. 逐个 putObject（小文件整体一次读入，内存占用 = 单文件大小，可控）
        List<FileObject> metas = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) {
                continue;
            }
            String safeFileName = com.example.campusrepair.security.FileSecurityValidator.validate(file);
            String objectKey = buildObjectKey(orderId, safeFileName);
            try (InputStream in = file.getInputStream()) {
                s3Client.putObject(PutObjectRequest.builder()
                                .bucket(minioProperties.getBucket())
                                .key(objectKey)
                                .contentType(file.getContentType())
                                .contentLength(file.getSize())
                                .build(),
                        RequestBody.fromInputStream(in, file.getSize()));
            } catch (Exception e) {
                throw translate(e, "MinIO 上传失败");
            }
            FileObject meta = new FileObject();
            meta.setFileName(safeFileName);
            meta.setObjectKey(objectKey);
            meta.setFileSize(file.getSize());
            meta.setContentType(file.getContentType());
            meta.setMd5(md5Of(file));
            meta.setFileType(TYPE_SMALL);
            meta.setOrderId(orderId);
            metas.add(meta);
        }
        if (metas.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "全部文件均为空文件");
        }
        // 2. 元数据批量落库：一条多行 VALUES 语句写 N 行，而不是 N 次单行提交
        return batchInsert(metas);
    }

    /** 批量写元数据：拼一条"N 行 VALUES + 参数化"的 INSERT，单次往返写入 */
    private List<FileObject> batchInsert(List<FileObject> metas) {
        LocalDateTime now = LocalDateTime.now();
        String row = "(?,?,?,?,?,?,?,?,?)";
        String placeholders = String.join(",", Collections.nCopies(metas.size(), row));
        String sql = "INSERT INTO file_object "
                + "(file_name, object_key, file_size, content_type, md5, file_type, order_id, upload_id, gmt_create) "
                + "VALUES " + placeholders;

        Object[] params = new Object[metas.size() * 9];
        for (int i = 0; i < metas.size(); i++) {
            FileObject m = metas.get(i);
            m.setGmtCreate(now);
            int b = i * 9;
            params[b] = m.getFileName();
            params[b + 1] = m.getObjectKey();
            params[b + 2] = m.getFileSize();
            params[b + 3] = m.getContentType();
            params[b + 4] = m.getMd5();
            params[b + 5] = m.getFileType();
            params[b + 6] = m.getOrderId();
            params[b + 7] = m.getUploadId();
            params[b + 8] = m.getGmtCreate();
        }
        jdbcTemplate.update(sql, params);

        // 按 objectKey 把自增主键查回来（比"推进 AUTO_INCREMENT 值"的估算方式可靠）
        String keys = String.join(",", Collections.nCopies(metas.size(), "?"));
        List<Map<String, Object>> idRows = jdbcTemplate.queryForList(
                "SELECT id, object_key FROM file_object WHERE object_key IN (" + keys + ")",
                metas.stream().map(FileObject::getObjectKey).toArray());
        Map<String, Long> keyToId = new HashMap<>();
        for (Map<String, Object> r : idRows) {
            keyToId.put((String) r.get("object_key"), ((Number) r.get("id")).longValue());
        }
        metas.forEach(m -> m.setId(keyToId.get(m.getObjectKey())));
        return metas;
    }

    /** ============================== 大文件：分片上传 ============================== */

    /**
     * 【要点·分片会话与断点】218行 内存 Map put + 222行 file_object.upload_id 列 INSERT 双写会话，重启/换实例由 resolveObjectKey(238行) 反查还原；
     * 断点三层各管一段：前端只记 uploadId+下标，分片本体在 MinIO multipart（listParts 可查），后端表兜底。
     * order_id、file_size 留空 = 半成品行，不会混进工单列表，合并时 UPDATE 转正（367行）。
     */
    @Override
    public Map<String, String> initMultipartUpload(String fileName, Long orderId) {
        requireMinioReady();
        String safeFileName = com.example.campusrepair.security.FileSecurityValidator.validateFileName(fileName);
        String objectKey = buildObjectKey(orderId, safeFileName);
        try {
            CreateMultipartUploadResponse init = s3Client.createMultipartUpload(
                    CreateMultipartUploadRequest.builder()
                            .bucket(minioProperties.getBucket())
                            .key(objectKey)
                            .build());
            String uploadId = init.uploadId();
            multipartSessions.put(uploadId, objectKey);

            // 会话落库（升级点）：init 即占一行记录，uploadId 反查 objectKey 由此还原，
            // order_id 留空、file_size 留空，合并时更新——上传中的半成品不会混进工单列表
            jdbcTemplate.update(
                    "INSERT INTO file_object (file_name, object_key, file_size, content_type, md5, "
                            + "file_type, order_id, upload_id, gmt_create) VALUES (?,?,?,?,?,?,?,?,?)",
                    safeFileName, objectKey, null, null, null, TYPE_MULTIPART, null, uploadId, LocalDateTime.now());

            log.info("初始化分片上传: uploadId={}, objectKey={}", uploadId, objectKey);
            Map<String, String> result = new HashMap<>();
            result.put("uploadId", uploadId);
            result.put("objectKey", objectKey);
            return result;
        } catch (Exception e) {
            throw translate(e, "初始化分片上传失败");
        }
    }

    /** 会话解析：内存缓存优先，未命中从 file_object 表反查（集群/重启场景），结果回填缓存 */
    private String resolveObjectKey(String uploadId) {
        String objectKey = multipartSessions.get(uploadId);
        if (objectKey != null) {
            return objectKey;
        }
        List<String> keys = jdbcTemplate.queryForList(
                "SELECT object_key FROM file_object WHERE upload_id = ? AND file_type = ? "
                        + "AND file_size IS NULL LIMIT 1",
                String.class, uploadId, TYPE_MULTIPART);
        if (keys.isEmpty()) {
            return null;
        }
        objectKey = keys.get(0);
        multipartSessions.put(uploadId, objectKey);
        return objectKey;
    }

    /**
     * 【要点·分片校验】267行 编号越界（S3 要求 1~10000）→ 271行 validateChunk 单片大小校验 → 274行 uploadPart 拿 eTag 返回。
     * 没有做"逐片 MD5 比对"，防线是 eTag + 合并后大小/魔数校验 + 前端失败重试三层。
     * 【要点·幂等】partNumber(chunkIndex) 就在 279行，同一 partNumber 重传 = 覆盖，天然幂等，乱序/重试都安全。
     */
    @Override
    public Map<String, Object> uploadMultipartChunk(String uploadId, int chunkIndex, MultipartFile chunk) {
        requireMinioReady();
        String objectKey = resolveObjectKey(uploadId);
        if (objectKey == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分片会话不存在或已过期: " + uploadId);
        }
        if (chunkIndex < 1 || chunkIndex > MAX_PART_NUMBER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "分片编号越界（S3 协议要求 1~" + MAX_PART_NUMBER + "）: " + chunkIndex);
        }
        com.example.campusrepair.security.FileSecurityValidator.validateChunk(chunk, MAX_CHUNK_SIZE);
        try (InputStream in = chunk.getInputStream()) {
            // S3 元件编号从 1 开始，同一 uploadId 内必须唯一
            UploadPartResponse part = s3Client.uploadPart(
                    UploadPartRequest.builder()
                            .bucket(minioProperties.getBucket())
                            .key(objectKey)
                            .uploadId(uploadId)
                            .partNumber(chunkIndex)
                            .build(),
                    RequestBody.fromInputStream(in, chunk.getSize()));
            Map<String, Object> result = new HashMap<>();
            result.put("chunkIndex", chunkIndex);
            result.put("etag", part.eTag());
            result.put("size", chunk.getSize());
            return result;
        } catch (Exception e) {
            throw translate(e, "分片上传失败");
        }
    }

    /**
     * 【要点·乱序如何重组】应用层不自己拼字节：308行起循环分页 listParts 拉全部 (partNumber, eTag) 清单，
     * 329行交给 MinIO 按 partNumber 排序原子合并——所以前端乱序/并发/断点补传结果都正确。
     * 【要点·合并后防线】342行 headObject 读真实大小（不信客户端报的）→ 355行 range bytes=0-31 读头 32 字节做魔数校验（防分片通道绕过小文件校验）。
     * 367行 UPDATE 把 init 预落的半成品行转正（补 file_size/order_id/md5）。
     */
    @Override
    public FileObject completeMultipartUpload(String uploadId, Long orderId, String md5) {
        requireMinioReady();
        String objectKey = resolveObjectKey(uploadId);
        if (objectKey == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分片会话不存在: " + uploadId);
        }
        // 分页拉取该 uploadId 的全部元件，组装合并清单
        List<CompletedPart> parts = new ArrayList<>();
        int marker = 0;
        while (true) {
            ListPartsResponse listing = s3Client.listParts(ListPartsRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(objectKey)
                    .uploadId(uploadId)
                    .partNumberMarker(marker > 0 ? marker : null)
                    .build());
            listing.parts().forEach(p -> parts.add(CompletedPart.builder()
                    .partNumber(p.partNumber())
                    .eTag(p.eTag())
                    .build()));
            if (!listing.isTruncated()) {
                break;
            }
            marker = listing.nextPartNumberMarker();
        }
        if (parts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有任何分片，无法合并");
        }

        try {
            s3Client.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(objectKey)
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build())
                    .build());
        } catch (Exception e) {
            throw translate(e, "分片合并失败");
        }
        multipartSessions.remove(uploadId);

        long size;
        try {
            HeadObjectResponse head = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(objectKey)
                    .build());
            size = head.contentLength();
        } catch (Exception e) {
            throw translate(e, "合并后读取对象信息失败");
        }
        // 合并后读取文件头做最终魔数校验，防止分片上传绕过小文件校验
        try (ResponseInputStream<GetObjectResponse> headStream = s3Client.getObject(
                GetObjectRequest.builder()
                        .bucket(minioProperties.getBucket())
                        .key(objectKey)
                        .range("bytes=0-31")
                        .build())) {
            com.example.campusrepair.security.FileSecurityValidator.validateMagic(
                    fileNameOfObjectKey(objectKey), headStream.readNBytes(32));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw translate(e, "合并后文件安全校验失败");
        }

        // 会话已终结：更新 init 时预落的行（补充大小/类型/归属工单/内容指纹），保持一行整记录
        String normalizedMd5 = normalizeMd5(md5);
        jdbcTemplate.update(
                "UPDATE file_object SET file_size = ?, content_type = ?, order_id = ?, md5 = ? "
                        + "WHERE upload_id = ? AND file_type = ? AND file_size IS NULL",
                size, MediaType.APPLICATION_OCTET_STREAM_VALUE, orderId, normalizedMd5, uploadId, TYPE_MULTIPART);

        FileObject meta = new FileObject();
        meta.setFileName(fileNameOfObjectKey(objectKey));
        meta.setObjectKey(objectKey);
        meta.setFileSize(size);
        meta.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        meta.setFileType(TYPE_MULTIPART);
        meta.setOrderId(orderId);
        meta.setUploadId(uploadId);
        meta.setMd5(normalizedMd5);
        meta.setGmtCreate(LocalDateTime.now());
        meta.setId(jdbcTemplate.queryForObject(
                "SELECT id FROM file_object WHERE upload_id = ? AND file_type = ? LIMIT 1",
                Long.class, uploadId, TYPE_MULTIPART));
        return meta;
    }

    /** ============================== 秒传 / 去重 ============================== */

    /**
     * 【要点·秒传与去重】前端先算整个文件 MD5（2MB 分块增量）→ 本方法：
     * 400行 normalizeMd5（只收 32 位十六进制，防注入）→ 411行查"同 MD5 且物理对象还在"的最早一条 →
     * 419行 headObject 回源确认（库里有记录不代表桶里有，防秒传出坏链接）→
     * 440行只插一行元数据（file_type=instant），复用同一 objectKey，物理文件一个字节不复制 = 去重。
     */
    @Override
    public Map<String, Object> checkInstantUpload(String md5, String fileName, Long orderId) {
        Map<String, Object> result = new HashMap<>();
        result.put("hit", false);
        String normalized = normalizeMd5(md5);
        if (normalized == null) {
            // 指纹缺失或格式不合法：按未命中处理，调用方走正常上传，不影响功能
            return result;
        }
        // 注意：这里不调用 requireMinioReady()。秒传只是上传前的"预检"，
        // MinIO 未就绪时应当安静地返回未命中（由后续真实上传给出明确报错），
        // 不能让预检把整个上传流程变成 500。
        if (s3Client == null) {
            return result;
        }
        FileObject source = fileObjectRepository
                .findFirstByMd5AndFileSizeIsNotNullOrderByIdAsc(normalized)
                .orElse(null);
        if (source == null) {
            return result;
        }
        // 库里有记录不代表物理对象还在（桶被清空/对象被删），必须回源确认，避免秒传出坏链接
        try {
            s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(source.getObjectKey())
                    .build());
        } catch (Exception e) {
            log.warn("秒传命中元数据但物理对象不存在，按未命中处理: md5={} objectKey={} reason={}",
                    normalized, source.getObjectKey(), e.getMessage());
            return result;
        }

        String name = (fileName == null || fileName.isBlank()) ? source.getFileName() : fileName.trim();
        FileObject meta = new FileObject();
        meta.setFileName(name);
        // 复用同一 objectKey：只追加一行元数据，物理文件不复制，这就是"去重"
        meta.setObjectKey(source.getObjectKey());
        meta.setFileSize(source.getFileSize());
        meta.setContentType(source.getContentType());
        meta.setMd5(normalized);
        meta.setFileType(TYPE_INSTANT);
        meta.setOrderId(orderId);
        meta.setGmtCreate(LocalDateTime.now());
        jdbcTemplate.update(
                "INSERT INTO file_object (file_name, object_key, file_size, content_type, md5, "
                        + "file_type, order_id, upload_id, gmt_create) VALUES (?,?,?,?,?,?,?,?,?)",
                meta.getFileName(), meta.getObjectKey(), meta.getFileSize(), meta.getContentType(),
                meta.getMd5(), meta.getFileType(), meta.getOrderId(), null, meta.getGmtCreate());
        // 同一 objectKey 可能已有多行（历史秒传），取最新一行的自增主键
        meta.setId(jdbcTemplate.queryForObject(
                "SELECT id FROM file_object WHERE object_key = ? ORDER BY id DESC LIMIT 1",
                Long.class, meta.getObjectKey()));

        long saved = meta.getFileSize() == null ? 0 : meta.getFileSize();
        log.info("[FILE] 秒传命中 md5={} fileId={} saved={}B objectKey={}",
                normalized, meta.getId(), saved, meta.getObjectKey());
        result.put("hit", true);
        result.put("file", meta);
        result.put("savedBytes", saved);
        return result;
    }

    /** 指纹格式校验：只接受 32 位十六进制，避免把用户输入直接拼进查询条件 */
    private String normalizeMd5(String md5) {
        if (md5 == null) {
            return null;
        }
        String value = md5.trim().toLowerCase();
        return value.matches("[0-9a-f]{32}") ? value : null;
    }

    /** 计算小文件内容指纹：同一份内容必得同一 MD5，供下次秒传/去重命中 */
    private String md5Of(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return DigestUtils.md5DigestAsHex(in);
        } catch (Exception e) {
            // 指纹只是加分项，计算失败不能阻断上传
            log.warn("计算文件 MD5 失败（不影响上传）: name={} reason={}",
                    file.getOriginalFilename(), e.getMessage());
            return null;
        }
    }

    /** ============================== 删除 ============================== */

    /**
     * 【要点·删除与秒传互保】496行 countByObjectKeyAndIdNot 引用计数：秒传共享同一 objectKey 多行元数据，
     * 删一条只删元数据（497行），引用归零才删物理对象（异常吞掉只记日志）——别的工单下载不受影响。
     * 492行 assertFileReadable 归属校验（学生只能删自己工单附件）；MinIO 未配置只清元数据不报错。
     */
    @Override
    public void deleteFile(Long fileId) {
        FileObject meta = fileObjectRepository.findById(fileId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在: " + fileId));
        // 与其他文件接口一致的归属校验：学生只能删自己工单的附件
        fileAccessGuard.assertFileReadable(meta);

        String objectKey = meta.getObjectKey();
        // 秒传/去重会让多条元数据共享同一 objectKey，先数一下除自己外还有没有别的引用
        long otherRefs = fileObjectRepository.countByObjectKeyAndIdNot(objectKey, fileId);
        fileObjectRepository.delete(meta);
        if (otherRefs > 0) {
            // 物理对象仍被其他附件引用，只移除这一行元数据，物理文件保留
            log.info("[FILE] 删除附件 fileId={} objectKey={}，仍有 {} 条记录引用，保留物理对象",
                    fileId, objectKey, otherRefs);
            return;
        }
        if (s3Client == null) {
            // MinIO 未配置：元数据已清理，不阻断请求
            log.warn("[FILE] 删除附件 fileId={}：MinIO 未配置，仅清理元数据", fileId);
            return;
        }
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(minioProperties.getBucket())
                    .key(objectKey)
                    .build());
            log.info("[FILE] 删除附件 fileId={} objectKey={}，引用已归零，物理对象已删除", fileId, objectKey);
        } catch (Exception e) {
            // 元数据已删，物理对象删失败对用户无感，留日志便于排查孤儿对象
            log.warn("[FILE] 物理对象删除失败（元数据已删）: fileId={} objectKey={} reason={}",
                    fileId, objectKey, e.getMessage());
        }
    }

    /** ============================== 下载 ============================== */

    /**
     * 【要点·下载安全】私有桶 + 预签名 URL（S3 签发，过期秒数取 application.properties 的 file.minio.url-expire-seconds，默认 1800），
     * 不暴露裸 MinIO 地址；校验走 assertFileReadable（FileAccessGuard 读规则统一入口）。
     */
    @Override
    public Map<String, String> getSignedUrl(Long fileId) {
        requireMinioReady();
        FileObject meta = fileObjectRepository.findById(fileId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在: " + fileId));
        fileAccessGuard.assertFileReadable(meta);
        long expireSec = Math.max(60, expireSeconds());
        try {
            String url = s3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                            .signatureDuration(Duration.ofSeconds(expireSec))
                            .getObjectRequest(GetObjectRequest.builder()
                                    .bucket(minioProperties.getBucket())
                                    .key(meta.getObjectKey())
                                    .build())
                            .build())
                    .url().toString();
            return Map.of("signedUrl", url, "fileName", String.valueOf(meta.getFileName()));
        } catch (Exception e) {
            throw translate(e, "生成签名 URL 失败");
        }
    }

    private long expireSeconds() {
        return minioProperties.getUrlExpireSeconds() > 0 ? minioProperties.getUrlExpireSeconds() : 1800;
    }

    @Override
    @Slave // 文件列表查询走从库
    public List<FileObject> listByOrder(Long orderId) {
        fileAccessGuard.assertOrderReadable(orderId);
        return fileObjectRepository.findByOrderId(orderId);
    }

    @Override
    public void downloadZip(List<Long> ids, HttpServletResponse response) {
        requireMinioReady();
        List<FileObject> metas = fileObjectRepository.findByIdIn(ids);
        if (metas.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可下载的文件");
        }
        for (FileObject meta : metas) {
            fileAccessGuard.assertFileReadable(meta);
        }
        // 简单配额保护：避免超大批量打包占用过多带宽/内存
        final int maxFiles = 50;
        final long maxTotalBytes = 200L * 1024 * 1024; // 200MB
        if (metas.size() > maxFiles) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次最多打包 " + maxFiles + " 个文件");
        }
        long total = 0;
        for (FileObject meta : metas) {
            if (meta.getFileSize() != null && meta.getFileSize() > 0) total += meta.getFileSize();
        }
        if (total > maxTotalBytes) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "打包文件总大小超出限制（200MB）");
        }

        String zipName = "campus-repair-files-" + System.currentTimeMillis() + ".zip";
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''"
                + URLEncoder.encode(zipName, StandardCharsets.UTF_8));
        try (java.util.zip.ZipOutputStream zipStream = new java.util.zip.ZipOutputStream(
                response.getOutputStream())) {
            byte[] buffer = new byte[8192];
            java.util.Set<String> usedNames = new java.util.HashSet<>();
            for (FileObject meta : metas) {
                // 流式从 MinIO 写入 ZIP，不在内存中拼接完整文件
                try (ResponseInputStream<GetObjectResponse> object = s3Client.getObject(
                        GetObjectRequest.builder()
                                .bucket(minioProperties.getBucket())
                                .key(meta.getObjectKey())
                                .build())) {
                    String entryName = safeZipEntryName(meta.getFileName(), meta.getId(), usedNames);
                    zipStream.putNextEntry(new java.util.zip.ZipEntry(entryName));
                    int n;
                    while ((n = object.read(buffer)) != -1) {
                        zipStream.write(buffer, 0, n);
                    }
                    zipStream.closeEntry();
                }
            }
            zipStream.finish();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("ZIP 打包下载失败: ids={}", ids, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "ZIP 打包下载失败: " + e.getMessage(), e);
        }
    }

    private String safeZipEntryName(String original, Long id, java.util.Set<String> usedNames) {
        String name = (original == null || original.isBlank()) ? ("file-" + id) : original;
        name = name.replace("\\", "/");
        if (name.contains("/")) {
            name = name.substring(name.lastIndexOf('/') + 1);
        }
        name = name.replaceAll("[\\r\\n\\t]", "_");
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (name.isBlank()) name = "file-" + id;
        String base = name;
        int dot = base.lastIndexOf('.');
        String prefix = dot > 0 ? base.substring(0, dot) : base;
        String suffix = dot > 0 ? base.substring(dot) : "";
        String candidate = base;
        int i = 1;
        while (!usedNames.add(candidate.toLowerCase())) {
            candidate = prefix + "-" + id + "-" + (i++) + suffix;
        }
        return candidate;
    }

    private void requireMinioReady() {
        if (s3Client == null || s3Presigner == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "MinIO 未配置：请先启动 campus-minio 容器（docker start campus-minio）并检查 file.minio.* 配置");
        }
        ensureBucket();
    }

    /**
     * 桶自检 + 自动创建（进程内一次）：组员克隆仓库后 MinIO 里是全新空桶区，
     * 首个文件请求会 HeadBucket 发现桶缺失并自动 create，无需手工装 mc 客户端。
     */
    private void ensureBucket() {
        if (bucketChecked) {
            return;
        }
        String bucket = minioProperties.getBucket();
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException absent) {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            log.info("MinIO 桶不存在，已自动创建: {}（新环境首次运行，属预期行为）", bucket);
        }
        bucketChecked = true;
    }

    /** 把 S3 SDK 异常翻译成带 HTTP 语义的提示（保留栈便于排障） */
    private ResponseStatusException translate(Exception e, String prefix) {
        if (e instanceof S3Exception s3e) {
            return new ResponseStatusException(
                    HttpStatus.resolve(s3e.statusCode()) == null
                            ? HttpStatus.INTERNAL_SERVER_ERROR
                            : HttpStatus.resolve(s3e.statusCode()),
                    prefix + ": " + s3e.getMessage(), e);
        }
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, prefix + ": " + e.getMessage(), e);
    }

    /** 对象键规则：uploads/{orderId 或 none}/{uuid}/{fileName}，防重名也防路径穿越 */
    private String buildObjectKey(Long orderId, String fileName) {
        String safeName = Optional.ofNullable(fileName).orElse("unnamed")
                .replace('\\', '_').replace('/', '_');
        String folder = orderId == null ? "none" : String.valueOf(orderId);
        return "uploads/" + folder + "/" + UUID.randomUUID() + "/" + safeName;
    }

    private String fileNameOfObjectKey(String objectKey) {
        int idx = objectKey.lastIndexOf('/');
        return idx < 0 ? objectKey : objectKey.substring(idx + 1);
    }

}
