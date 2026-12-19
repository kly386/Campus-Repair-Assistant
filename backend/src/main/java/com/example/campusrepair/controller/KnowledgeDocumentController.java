package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.ChunkEditRequest;
import com.example.campusrepair.dto.ReviewRequest;
import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.KnowledgeDocumentIngestionService;
import com.example.campusrepair.service.KnowledgeDocumentReviewService;
import com.example.campusrepair.service.KnowledgeDocumentService;
import com.example.campusrepair.service.DocumentIndexService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 知识库文档管理接口（管理员，权限码 knowledge:manage）。
 *
 * <p>覆盖上传、解析触发、分块预览与审核；索引状态与发布由后续阶段接入。
 */
@RestController
@RequestMapping("/api/knowledge/documents")
@RequiredArgsConstructor
public class KnowledgeDocumentController {

    private final KnowledgeDocumentService documentService;
    private final KnowledgeDocumentIngestionService ingestionService;
    private final KnowledgeDocumentReviewService reviewService;
    private final DocumentIndexService indexService;

    /** 上传文档（PDF / DOCX / TXT），上传成功后自动提交异步解析 */
    @PostMapping
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> upload(@RequestParam("file") MultipartFile file,
                                          @RequestParam(value = "categoryId", required = false) Long categoryId) {
        KbDocument document = documentService.upload(AuthContext.userId(), file, categoryId);
        ingestionService.submitParse(document.getId());
        return ApiResponse.success("上传成功，已开始解析", document);
    }

    /** 重新解析（失败重试） */
    @PostMapping("/{id}/parse")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> parse(@PathVariable Long id) {
        documentService.get(id);
        ingestionService.submitParse(id);
        return ApiResponse.success("已提交解析", null);
    }

    /** 重建索引：索引文本（文档名/章节标题）变更后，对已发布文档重新嵌入并校验写入 */
    @PostMapping("/{id}/reindex")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> reindex(@PathVariable Long id) {
        documentService.get(id);
        indexService.submitReindex(id);
        return ApiResponse.success("已提交重建索引", null);
    }

    /** 分块预览 */
    @GetMapping("/{id}/chunks")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KbDocumentChunk>> chunks(@PathVariable Long id) {
        return ApiResponse.success(ingestionService.listChunks(id));
    }

    /** 编辑分块内容（需重新审核） */
    @PutMapping("/{id}/chunks/{chunkId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocumentChunk> updateChunk(@PathVariable Long id,
                                                    @PathVariable Long chunkId,
                                                    @Valid @RequestBody ChunkEditRequest request) {
        return ApiResponse.success("分块已保存，需重新审核",
                reviewService.updateChunk(id, chunkId, request.getContent()));
    }

    /** 删除分块（不进入索引） */
    @DeleteMapping("/{id}/chunks/{chunkId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> deleteChunk(@PathVariable Long id, @PathVariable Long chunkId) {
        reviewService.deleteChunk(id, chunkId);
        return ApiResponse.success("分块已删除", null);
    }

    /** 单块审核 */
    @PostMapping("/{id}/chunks/{chunkId}/review")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> reviewChunk(@PathVariable Long id,
                                         @PathVariable Long chunkId,
                                         @Valid @RequestBody ReviewRequest request) {
        reviewService.reviewChunk(id, chunkId, Boolean.TRUE.equals(request.getApproved()));
        return ApiResponse.success("审核完成", null);
    }

    /** 文档级审核：通过后进入 INDEXING 并触发索引 */
    @PostMapping("/{id}/review")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> reviewDocument(@PathVariable Long id,
                                                  @Valid @RequestBody ReviewRequest request) {
        boolean approved = Boolean.TRUE.equals(request.getApproved());
        KbDocument document = reviewService.submitReview(id, approved);
        if (approved) {
            indexService.submitIndex(id);
        }
        return ApiResponse.success(approved ? "审核通过，正在索引" : "已拒绝", document);
    }

    /** 文档列表，可按状态/类别过滤 */
    @GetMapping
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KbDocument>> list(@RequestParam(required = false) String status,
                                              @RequestParam(required = false) Long categoryId) {
        return ApiResponse.success(documentService.list(status, categoryId));
    }

    /** 文档详情 */
    @GetMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> detail(@PathVariable Long id) {
        return ApiResponse.success(documentService.get(id));
    }

    /** 停用文档（检索不可见），并尝试清理向量；清理失败不影响可见性 */
    @PostMapping("/{id}/offline")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> offline(@PathVariable Long id) {
        documentService.offline(id);
        indexService.removeDocumentVectors(id);
        return ApiResponse.success("文档已停用", null);
    }

    /** 重新启用文档并重建索引 */
    @PostMapping("/{id}/enable")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> enable(@PathVariable Long id) {
        KbDocument document = documentService.enable(id);
        indexService.retryIndex(id);
        return ApiResponse.success("已提交启用，正在重建索引", document);
    }

    /** 显式重试失败索引 */
    @PostMapping("/{id}/index/retry")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> retryIndex(@PathVariable Long id) {
        indexService.retryIndex(id);
        return ApiResponse.success("已提交索引重试", null);
    }

    /** 永久删除文档、分块、原始文件和派生向量 */
    @DeleteMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        documentService.delete(id);
        return ApiResponse.success("文档已永久删除", null);
    }
}
