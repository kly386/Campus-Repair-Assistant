package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.MinioProperties;
import com.example.campusrepair.entity.FileObject;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.FileObjectRepository;
import com.example.campusrepair.security.FileAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 附件删除逻辑测试：元数据与物理对象的清理边界。
 *
 * <p>核心不变量：物理对象只有在"没有其他记录引用"时才删除——秒传/去重会让
 * 多条元数据共享同一 objectKey，先删物理文件会让其他工单的附件变 404。</p>
 */
@ExtendWith(MockitoExtension.class)
class MinioFileStorageServiceImplDeleteTest {

    private static final long FILE_ID = 5L;
    private static final String OBJECT_KEY = "uploads/order-10/demo.pdf";

    @Mock
    private MinioProperties minioProperties;
    @Mock
    private FileObjectRepository fileObjectRepository;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private FileAccessGuard fileAccessGuard;
    @Mock
    private S3Client s3Client;

    private MinioFileStorageServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MinioFileStorageServiceImpl(
                minioProperties, fileObjectRepository, jdbcTemplate, fileAccessGuard);
        ReflectionTestUtils.setField(service, "s3Client", s3Client);
        // 删除路径多数用不到 bucket，strict stubs 下用 lenient 避免误报
        lenient().when(minioProperties.getBucket()).thenReturn("campus-repair");
    }

    private FileObject meta() {
        FileObject meta = new FileObject();
        meta.setId(FILE_ID);
        meta.setFileName("demo.pdf");
        meta.setOrderId(10L);
        meta.setObjectKey(OBJECT_KEY);
        return meta;
    }

    /** 无其他引用：元数据与物理对象一并删除 */
    @Test
    void shouldDeleteObjectWhenNoOtherReferences() {
        FileObject meta = meta();
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.of(meta));
        when(fileObjectRepository.countByObjectKeyAndIdNot(OBJECT_KEY, FILE_ID)).thenReturn(0L);

        service.deleteFile(FILE_ID);

        verify(fileAccessGuard).assertFileReadable(meta);
        verify(fileObjectRepository).delete(meta);
        verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    }

    /** 其他记录仍引用同一 objectKey：只删元数据，物理对象保留（秒传共享保护） */
    @Test
    void shouldKeepObjectWhenOtherReferencesRemain() {
        FileObject meta = meta();
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.of(meta));
        when(fileObjectRepository.countByObjectKeyAndIdNot(OBJECT_KEY, FILE_ID)).thenReturn(2L);

        service.deleteFile(FILE_ID);

        verify(fileObjectRepository).delete(meta);
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    /** 文件不存在：404，且不动任何数据 */
    @Test
    void shouldFailFastWhenFileMissing() {
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.empty());

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.deleteFile(FILE_ID));
        assertEquals(404, e.getStatusCode().value());
        verify(fileObjectRepository, never()).delete(any(FileObject.class));
        verifyNoInteractions(s3Client);
    }

    /** 权限校验不过：不碰元数据也不碰对象 */
    @Test
    void shouldAbortWhenGuardDenies() {
        FileObject meta = meta();
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.of(meta));
        doThrow(AuthException.forbidden("无权删除该工单附件", ErrorCode.ORDER_ACCESS_DENIED, "ORDER"))
                .when(fileAccessGuard).assertFileReadable(meta);

        assertThrows(AuthException.class, () -> service.deleteFile(FILE_ID));
        verify(fileObjectRepository, never()).delete(any(FileObject.class));
        verifyNoInteractions(s3Client);
    }

    /** 物理对象删除失败：不向用户抛错（元数据已删，对象留待后续清理） */
    @Test
    void shouldSwallowObjectDeletionFailure() {
        FileObject meta = meta();
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.of(meta));
        when(fileObjectRepository.countByObjectKeyAndIdNot(OBJECT_KEY, FILE_ID)).thenReturn(0L);
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(S3Exception.builder().message("minio down").build());

        assertDoesNotThrow(() -> service.deleteFile(FILE_ID));
        verify(fileObjectRepository).delete(meta);
    }

    /** MinIO 未配置（s3Client 为 null）：只清元数据，不抛 NPE */
    @Test
    void shouldCleanMetadataWhenMinioAbsent() {
        FileObject meta = meta();
        when(fileObjectRepository.findById(FILE_ID)).thenReturn(Optional.of(meta));
        when(fileObjectRepository.countByObjectKeyAndIdNot(OBJECT_KEY, FILE_ID)).thenReturn(0L);
        ReflectionTestUtils.setField(service, "s3Client", null);

        assertDoesNotThrow(() -> service.deleteFile(FILE_ID));
        verify(fileObjectRepository).delete(meta);
        verifyNoInteractions(s3Client);
    }
}
