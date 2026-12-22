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

    /**
     * 上传文档（PDF / DOCX / TXT），上传成功后自动提交异步解析
     *
     * <p>POST /api/knowledge/documents —— 入参：multipart file（必填）+ categoryId（可选）；
     * 返回 KbDocument；权限 knowledge:manage；
     * 副作用：文件落盘、写 kb_document 记录，并异步提交解析任务（不等待解析完成）。
     */
    @PostMapping
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> upload(@RequestParam("file") MultipartFile file,
                                          @RequestParam(value = "categoryId", required = false) Long categoryId) {
        KbDocument document = documentService.upload(AuthContext.userId(), file, categoryId);
        ingestionService.submitParse(document.getId());
        return ApiResponse.success("上传成功，已开始解析", document);
    }

    /**
     * 重新解析（失败重试）
     *
     * <p>POST /api/knowledge/documents/{id}/parse —— 入参为路径变量 id（文档不存在则 404）；
     * 无返回体内容；权限 knowledge:manage；副作用：再次异步提交解析任务，覆盖旧分块。
     */
    @PostMapping("/{id}/parse")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> parse(@PathVariable Long id) {
        documentService.get(id);
        ingestionService.submitParse(id);
        return ApiResponse.success("已提交解析", null);
    }

    /**
     * 重建索引：索引文本（文档名/章节标题）变更后，对已发布文档重新嵌入并校验写入
     *
     * <p>POST /api/knowledge/documents/{id}/reindex —— 入参为路径变量 id（文档不存在则 404）；
     * 无返回体内容；权限 knowledge:manage；副作用：异步提交重建索引任务。
     */
    @PostMapping("/{id}/reindex")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> reindex(@PathVariable Long id) {
        documentService.get(id);
        indexService.submitReindex(id);
        return ApiResponse.success("已提交重建索引", null);
    }

    /**
     * 分块预览
     *
     * <p>GET /api/knowledge/documents/{id}/chunks —— 入参为路径变量 id；
     * 返回该文档全部分块（KbDocumentChunk 列表，含审核状态）；权限 knowledge:manage；只读接口。
     */
    @GetMapping("/{id}/chunks")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KbDocumentChunk>> chunks(@PathVariable Long id) {
        return ApiResponse.success(ingestionService.listChunks(id));
    }

    /**
     * 编辑分块内容（需重新审核）
     *
     * <p>PUT /api/knowledge/documents/{id}/chunks/{chunkId} —— 入参为两个路径变量与
     * ChunkEditRequest（content @NotBlank）；返回更新后的 KbDocumentChunk；权限 knowledge:manage；
     * 副作用：写入 editedContent 并重算 contentHash，分块回到 REVIEW_PENDING、
     * 向量/BM25 索引状态重置 PENDING，文档推进为 REVIEWING，需再次审核才发布。
     */
    @PutMapping("/{id}/chunks/{chunkId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocumentChunk> updateChunk(@PathVariable Long id,
                                                    @PathVariable Long chunkId,
                                                    @Valid @RequestBody ChunkEditRequest request) {
        return ApiResponse.success("分块已保存，需重新审核",
                reviewService.updateChunk(id, chunkId, request.getContent()));
    }

    /**
     * 删除分块（不进入索引）
     *
     * <p>DELETE /api/knowledge/documents/{id}/chunks/{chunkId} —— 入参为两个路径变量；
     * 无返回体内容；权限 knowledge:manage；副作用：分块软删（chunk_status=DELETED、
     * review_status=REJECTED，不物理删行），文档推进为 REVIEWING，该块不再计入可发布集合。
     */
    @DeleteMapping("/{id}/chunks/{chunkId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> deleteChunk(@PathVariable Long id, @PathVariable Long chunkId) {
        reviewService.deleteChunk(id, chunkId);
        return ApiResponse.success("分块已删除", null);
    }

    /**
     * 单块审核
     *
     * <p>POST /api/knowledge/documents/{id}/chunks/{chunkId}/review —— 入参为两个路径变量与
     * ReviewRequest（approved 缺省按 false 即拒绝处理）；无返回体内容；权限 knowledge:manage；
     * 副作用：通过则 APPROVED+ACTIVE，拒绝则 REJECTED+INACTIVE（不进索引），文档推进为 REVIEWING。
     */
    @PostMapping("/{id}/chunks/{chunkId}/review")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> reviewChunk(@PathVariable Long id,
                                         @PathVariable Long chunkId,
                                         @Valid @RequestBody ReviewRequest request) {
        reviewService.reviewChunk(id, chunkId, Boolean.TRUE.equals(request.getApproved()));
        return ApiResponse.success("审核完成", null);
    }

    /**
     * 文档级审核：通过后进入 INDEXING 并触发索引
     *
     * <p>POST /api/knowledge/documents/{id}/review —— 入参路径变量 id 与 ReviewRequest（approved）；
     * 返回更新后的 KbDocument；权限 knowledge:manage；
     * 副作用：通过时 PENDING 分块自动 APPROVED、文档置 INDEXING 并异步提交索引任务；
     * 拒绝时全部分块 REJECTED+INACTIVE、文档置 REJECTED。无可发布分块时服务层抛 409。
     */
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

    /**
     * 文档列表，可按状态/类别过滤
     *
     * <p>GET /api/knowledge/documents?status=&categoryId= —— 两个查询串均可省略；
     * 返回 KbDocument 列表；权限 knowledge:manage；只读接口，无副作用。
     */
    @GetMapping
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KbDocument>> list(@RequestParam(required = false) String status,
                                              @RequestParam(required = false) Long categoryId) {
        return ApiResponse.success(documentService.list(status, categoryId));
    }

    /**
     * 文档详情
     *
     * <p>GET /api/knowledge/documents/{id} —— 入参为路径变量 id（不存在则 404）；
     * 返回 KbDocument；权限 knowledge:manage；只读接口，无副作用。
     */
    @GetMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> detail(@PathVariable Long id) {
        return ApiResponse.success(documentService.get(id));
    }

    /**
     * 停用文档（检索不可见），并尝试清理向量；清理失败不影响可见性
     *
     * <p>POST /api/knowledge/documents/{id}/offline —— 入参为路径变量 id；
     * 无返回体内容；权限 knowledge:manage；副作用：文档置停用状态（检索侧立即不可见），
     * 随后尝试删除该文档的派生向量；向量清理失败只记日志，不影响停用结果。
     */
    @PostMapping("/{id}/offline")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> offline(@PathVariable Long id) {
        documentService.offline(id);
        indexService.removeDocumentVectors(id);
        return ApiResponse.success("文档已停用", null);
    }

    /**
     * 重新启用文档并重建索引
     *
     * <p>POST /api/knowledge/documents/{id}/enable —— 入参为路径变量 id；
     * 返回启用后的 KbDocument；权限 knowledge:manage；副作用：文档重新可见并异步提交索引重试任务。
     */
    @PostMapping("/{id}/enable")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KbDocument> enable(@PathVariable Long id) {
        KbDocument document = documentService.enable(id);
        indexService.retryIndex(id);
        return ApiResponse.success("已提交启用，正在重建索引", document);
    }

    /**
     * 显式重试失败索引
     *
     * <p>POST /api/knowledge/documents/{id}/index/retry —— 入参为路径变量 id；
     * 无返回体内容；权限 knowledge:manage；副作用：重置失败分块的索引状态并异步重建索引。
     */
    @PostMapping("/{id}/index/retry")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> retryIndex(@PathVariable Long id) {
        indexService.retryIndex(id);
        return ApiResponse.success("已提交索引重试", null);
    }

    /**
     * 永久删除文档、分块、原始文件和派生向量
     *
     * <p>DELETE /api/knowledge/documents/{id} —— 入参为路径变量 id；
     * 无返回体内容；权限 knowledge:manage；副作用：物理删除数据库记录与磁盘文件，
     * 并清理向量；此操作不可回滚（区别于知识条目的软删除）。
     */
    @DeleteMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        documentService.delete(id);
        return ApiResponse.success("文档已永久删除", null);
    }
}
