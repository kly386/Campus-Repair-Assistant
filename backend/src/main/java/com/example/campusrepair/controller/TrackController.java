package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.InteractionGraphView;
import com.example.campusrepair.dto.RecommendationView;
import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.entity.TrackEvent;
import com.example.campusrepair.mq.BehaviorEventPublisher;
import com.example.campusrepair.service.BehaviorAnalyticsService;
import com.example.campusrepair.service.TrackService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
 *              这些接口是登录用户的自助数据接口，属于“登录即可访问”的公例外范围，
 *              不额外声明 {@code @RequirePermission}，但 userId 始终取自服务端会话。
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

    private final BehaviorAnalyticsService behaviorAnalyticsService;

    private final BehaviorEventPublisher behaviorEventPublisher;

    /** 埋点上报：页面点击、点赞、收藏、分享、停留时长都走这里 */
    @PostMapping("/track")
    public ApiResponse<Void> track(@Valid @RequestBody(required = false) TrackEventRequest request) {
        try {
            Long userId = AuthContext.userId();
            // 优先发MQ异步处理；MQ未开启/发送失败则同步落库兜底
            if (!behaviorEventPublisher.publish(userId, request)) {
                trackService.report(userId, request);
            }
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
     * 当前用户的交互图。
     *
     * <p>节点为用户、页面与知识/工单资源，边为行为权重；前端用 ECharts graph 渲染，
     * 也可作为后续图神经网络（GNN）推荐的输入。</p>
     */
    @GetMapping("/profile/graph")
    public ApiResponse<InteractionGraphView> graph(
            @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.success(behaviorAnalyticsService.interactionGraph(AuthContext.userId(), days));
    }

    /**
     * 画像驱动的推荐列表（可解释规则打分）
     *
     * @Description 综合内容热度、个人点击/点赞/收藏/分享、类别偏好与新鲜度排序，
     *              返回 score 与 reason，便于展示推荐依据，也方便后续替换成 ML/DL 排序。
     */
    @GetMapping("/profile/recommend")
    public ApiResponse<List<RecommendationView>> recommend(
            @RequestParam(defaultValue = "8") int limit) {
        return ApiResponse.success(behaviorAnalyticsService.recommend(AuthContext.userId(), limit));
    }
}
