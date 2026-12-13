package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.search.model.DeepPageResult;
import com.example.campusrepair.search.model.SearchPage;
import com.example.campusrepair.search.model.SuggestItem;
import com.example.campusrepair.search.service.SearchQueryService;
import com.example.campusrepair.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 搜索查询接口。
 *
 * <p>对应课程要求的五个能力：</p>
 * <ol>
 *   <li>全文检索 + 高亮：{@code GET /api/search}；</li>
 *   <li>输入联想：{@code GET /api/search/suggest}；</li>
 *   <li>语义搜索：{@code GET /api/search/semantic}；</li>
 *   <li>错别字容错：{@code mode=FUZZY/AUTO}，响应带 correctedQuery；</li>
 *   <li>千万级深分页：{@code GET /api/search/deep-page}。</li>
 * </ol>
 *
 * <p>所有接口都要求 {@code menu:search} 权限，不能只靠前端隐藏菜单。</p>
 */
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
@RequirePermission("menu:search")
public class SearchController {

    private final SearchQueryService queryService;

    /**
     * 统一搜索。
     *
     * @param q         关键词
     * @param docType   ALL / ORDER / KNOWLEDGE
     * @param mode      FULLTEXT / FUZZY / SEMANTIC / AUTO
     * @param page      页码，从 1 开始
     * @param size      每页条数，1~100
     * @param highlight 是否返回 &lt;mark&gt; 高亮
     * @param cursor    上一页返回的 nextCursor，用于稳定翻页
     */
    @GetMapping
    public ApiResponse<SearchPage> search(
            @RequestParam(name = "q", defaultValue = "") String q,
            @RequestParam(defaultValue = "ALL") String docType,
            @RequestParam(defaultValue = "AUTO") String mode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "true") boolean highlight,
            @RequestParam(required = false) String cursor) {
        return ApiResponse.success(queryService.search(q, docType, mode, page, size, highlight, cursor, null));
    }

    /** 搜索联想：completion suggester + search_as_you_type 双通道。 */
    @GetMapping("/suggest")
    public ApiResponse<List<SuggestItem>> suggest(
            @RequestParam(name = "q", defaultValue = "") String q,
            @RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.success(queryService.suggest(q, limit));
    }

    /** 语义搜索：ES dense_vector kNN，无向量时自动降级同义词检索。 */
    @GetMapping("/semantic")
    public ApiResponse<SearchPage> semantic(
            @RequestParam(name = "q", defaultValue = "") String q,
            @RequestParam(defaultValue = "ALL") String docType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "true") boolean highlight) {
        return ApiResponse.success(queryService.search(
                q, docType, "SEMANTIC", page, size, highlight, null, null));
    }

    /**
     * 千万级深分页对比。
     *
     * <p>默认 offset=4100000、size=10：<br>
     * {@code mode=FROM} 发送 from=4100000；<br>
     * {@code mode=SEARCH_AFTER} 发送 search_after=[4099999]，并按 seq 升序。</p>
     */
    @GetMapping("/deep-page")
    public ApiResponse<DeepPageResult> deepPage(
            @RequestParam(defaultValue = "漏水") String q,
            @RequestParam(defaultValue = "4100000") long offset,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "SEARCH_AFTER") String mode,
            @RequestParam(defaultValue = "false") boolean pit) {
        return ApiResponse.success(queryService.deepPage(q, offset, size, mode, pit));
    }
}
