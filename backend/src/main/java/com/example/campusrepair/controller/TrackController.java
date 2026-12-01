package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.entity.TrackEvent;
import com.example.campusrepair.service.TrackService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 行为埋点与用户画像接口
 *
 * @Description 埋点上报走 {@link #track}，userId 一律从登录态取（AuthContext），
 *              前端传入的 userId 会被忽略；画像查询优先返回内存实时特征。
 * @Author 课程作业（任务2）
 * @Date 2026-12-01
 * @Version 1.0
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TrackController {

    private final TrackService trackService;

    private final JdbcTemplate jdbcTemplate;

    /** 埋点上报：页面点击、点赞、收藏、分享、停留时长都走这里 */
    @PostMapping("/track")
    public ApiResponse<Void> track(@Valid @RequestBody(required = false) TrackEventRequest request) {
        try {
            trackService.report(AuthContext.userId(), request);
        } catch (Exception e) {
            // 埋点是旁路功能，任何异常都不能影响用户主流程
            log.warn("[TRACK] 埋点上报失败，已忽略: {}", e.getMessage());
        }
        return ApiResponse.success("ok", null);
    }

    /** 我的实时画像（内存优先，毫秒级） */
    @GetMapping("/profile/me")
    public ApiResponse<UserProfileView> me() {
        return ApiResponse.success(trackService.profile(AuthContext.userId()));
    }

    /** 我最近 20 条埋点，用于自查采集是否正确 */
    @GetMapping("/profile/events")
    public ApiResponse<List<Map<String, Object>>> myEvents() {
        List<TrackEvent> events = trackService.recentEvents(AuthContext.userId());
        List<Map<String, Object>> list = new ArrayList<>(events.size());
        for (TrackEvent event : events) {
            Map<String, Object> item = new LinkedHashMap<>(8);
            item.put("id", event.getId());
            item.put("eventType", event.getEventType());
            item.put("targetType", event.getTargetType());
            item.put("targetId", event.getTargetId());
            item.put("page", event.getPage());
            item.put("durationMs", event.getDurationMs());
            item.put("eventTime", event.getEventTime() == null ? null : event.getEventTime().toString());
            list.add(item);
        }
        return ApiResponse.success(list);
    }

    /**
     * 画像驱动的推荐列表（召回雏形）
     *
     * @Description 只做最简单的「已审核知识条目按有用数召回」，用于给点赞/收藏/分享这些
     *              互动行为提供落点，也是后续在线打分的输入；结果表缺失时返回空列表。
     */
    @GetMapping("/profile/recommend")
    public ApiResponse<List<Map<String, Object>>> recommend() {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, title, keyword, question, answer, helpful FROM knowledge_base "
                            + "WHERE is_deleted = 0 AND review_status = 'APPROVED' "
                            + "ORDER BY helpful DESC, id DESC LIMIT 6");
            for (Map<String, Object> row : rows) {
                Map<String, Object> item = new LinkedHashMap<>(6);
                item.put("id", row.get("id"));
                item.put("title", row.get("title"));
                item.put("keyword", row.get("keyword"));
                item.put("question", row.get("question"));
                item.put("answer", row.get("answer"));
                item.put("helpful", row.get("helpful"));
                list.add(item);
            }
        } catch (Exception e) {
            log.warn("[TRACK] 推荐知识查询失败（可能知识库为空）: {}", e.getMessage());
        }
        return ApiResponse.success(list);
    }
}
