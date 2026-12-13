package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.search.client.EsClient;
import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.model.BenchStatus;
import com.example.campusrepair.search.service.SearchBenchmarkService;
import com.example.campusrepair.search.service.SearchIndexService;
import com.example.campusrepair.search.service.SearchSyncService;
import com.example.campusrepair.search.sync.CanalBinlogSyncService;
import com.example.campusrepair.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 搜索运维接口：索引重建、千万级压测数据生成、CDC 状态。
 *
 * <p>这些操作可能长时间占用 ES/CPU，统一要求 {@code search:manage} 权限，
 * 只授予管理员角色。</p>
 */
@RestController
@RequestMapping("/api/search/admin")
@RequiredArgsConstructor
@RequirePermission("search:manage")
public class SearchAdminController {

    private final SearchSyncService syncService;
    private final SearchBenchmarkService benchmarkService;
    private final CanalBinlogSyncService canalBinlogSyncService;
    private final SearchIndexService indexService;
    private final SearchProperties properties;
    private final EsClient esClient;

    /** 搜索模块总览：ES 连通性、索引文档数、双写/CDC/压测进度。 */
    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> status() {
        Map<String, Object> result = new LinkedHashMap<>(syncService.status());
        result.put("esReachable", esClient.ping());
        result.put("bench", benchmarkService.status());
        result.put("cdc", canalBinlogSyncService.status());
        try {
            result.put("businessCount", indexService.count(properties.getIndex()));
        } catch (Exception e) {
            result.put("businessCountError", e.getMessage());
        }
        try {
            result.put("benchCount", indexService.count(properties.getBenchIndex()));
        } catch (Exception e) {
            result.put("benchCountError", e.getMessage());
        }
        return ApiResponse.success(result);
    }

    /** 全量重建业务索引：MySQL 现有工单 + 已审核知识库 → ES。 */
    @PostMapping("/reindex")
    public ApiResponse<Map<String, Object>> reindex() {
        return ApiResponse.success("全量重建完成", syncService.rebuildAll());
    }

    /**
     * 启动千万级压测数据生成。
     *
     * @param total 目标条数；<=0 使用 app.search.bench-total（默认 1000 万）
     * @param reset true=删除旧压测索引后从 0 生成；false=按已有条数续传
     */
    @PostMapping("/bench/generate")
    public ApiResponse<BenchStatus> generate(@RequestParam(defaultValue = "0") long total,
                                              @RequestParam(defaultValue = "false") boolean reset) {
        return ApiResponse.success("压测数据生成任务已启动", benchmarkService.start(total, reset));
    }

    @GetMapping("/bench/status")
    public ApiResponse<BenchStatus> benchStatus() {
        return ApiResponse.success(benchmarkService.status());
    }

    @PostMapping("/bench/cancel")
    public ApiResponse<BenchStatus> cancel() {
        return ApiResponse.success("已请求取消，当前批次结束后停止", benchmarkService.cancel());
    }

    /** 删除千万级压测索引，释放磁盘。 */
    @DeleteMapping("/bench")
    public ApiResponse<BenchStatus> deleteBench() {
        return ApiResponse.success("压测索引已删除", benchmarkService.reset());
    }
}
