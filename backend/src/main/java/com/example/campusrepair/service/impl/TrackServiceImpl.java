package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.entity.TrackEvent;
import com.example.campusrepair.entity.UserProfile;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.repository.TrackEventRepository;
import com.example.campusrepair.repository.UserProfileRepository;
import com.example.campusrepair.service.TrackService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 行为埋点与实时特征服务实现
 *
 * @Description 三段链路：
 *              1）上报：明细写 track_event（服务端补 userId/eventTime），
 *                 同时用 ConcurrentHashMap + 原子类在内存里做实时特征累加；
 *              2）查询：直接读内存，毫秒级返回；内存未命中回落 user_profile；
 *              3）落库：@Scheduled 每 5 分钟把内存快照 upsert 到 user_profile。
 *
 *              工程约束（对应课程 PPT 定时器部分）：
 *              - 定时任务内部整体 try-catch，异常绝不上抛，避免调度线程被终止；
 *              - 用 fixedDelay 而不是 fixedRate：落库涉及 DB I/O、耗时不确定，
 *                fixedDelay 在上轮结束后再计时，天然避免任务堆叠；
 *              - @Scheduled 只在单实例内生效，多实例部署会重复执行（PPT 坑点2），
 *                本项目为小组单机演示，集群场景应迁移到 stream-job 的 Flink 作业。
 * @Author 课程作业（任务2）
 * @Date 2026-12-01
 * @Version 1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackServiceImpl implements TrackService {

    /** 允许的事件类型，与前端 utils/track.js 保持一致 */
    private static final Set<String> ALLOWED_TYPES =
            Set.of("pageview", "impression", "click", "like", "favorite", "share", "stay");

    /** 单条停留时长上限 30 分钟：标签页长期挂后台会产生离谱数值，截断避免污染特征 */
    private static final int MAX_STAY_MS = 30 * 60 * 1000;

    private final TrackEventRepository trackEventRepository;

    private final UserProfileRepository userProfileRepository;

    private final StreamEventPublisher streamEventPublisher;

    /** 实时特征累加器：userId -> 累加器；ConcurrentHashMap 保证并发上报安全 */
    private final ConcurrentHashMap<Long, FeatureAcc> cache = new ConcurrentHashMap<>();

    /**
     * 启动时把数据库快照回填到内存。
     * 否则服务一重启，内存从零开始，画像会短暂「归零」。
     * 表未建（未执行 track-profile.sql）时只告警，不影响启动。
     */
    @PostConstruct
    public void init() {
        try {
            List<UserProfile> snapshots = userProfileRepository.findAll();
            for (UserProfile snapshot : snapshots) {
                cache.put(snapshot.getUserId(), FeatureAcc.of(snapshot));
            }
            log.info("[TRACK] 画像快照回填完成，user 数={}", snapshots.size());
        } catch (Exception e) {
            log.warn("[TRACK] 画像快照回填失败（可能未执行 docs/sql/track-profile.sql）: {}", e.getMessage());
        }
    }

    @Override
    public void report(Long userId, TrackEventRequest request) {
        if (userId == null || request == null) {
            return;
        }
        // （1）白名单校验：只认 7 种事件
        String type = request.getEventType() == null ? "" : request.getEventType().trim().toLowerCase();
        if (!ALLOWED_TYPES.contains(type)) {
            log.debug("[TRACK] 忽略未知事件类型 type={}", type);
            return;
        }
        //（2）停留时长归一化：非 stay 事件一律 0，超过 30 分钟截断
        int duration = normalizeDuration(type, request.getDurationMs());
        String eventId = trimToNull(request.getEventId());
        if (eventId == null) {
            eventId = java.util.UUID.randomUUID().toString();
        }

        // （1）组装一条埋点明细（eventTime 用服务端时间，防篡改）
        TrackEvent event = new TrackEvent();
        event.setUserId(userId);
        event.setEventType(type);
        event.setTargetType(trimToNull(request.getTargetType()));
        event.setTargetId(request.getTargetId());
        event.setPage(trimToNull(request.getPage()));
        event.setDurationMs(duration);
        event.setSessionId(trimToNull(request.getSessionId()));
        event.setEventTime(LocalDateTime.now());

        //（2） 明细写进 track_event表
        try {
            trackEventRepository.save(event);
        } catch (Exception e) {
            // 明细落库失败不能影响前端页面，内存特征照常累加
            log.warn("[TRACK] 埋点入库失败 user={} type={} reason={}", userId, type, e.getMessage());
        }

        // ！！！旁路：把埋点发给 Kafka，交给 Flink 实时聚合画像（未开启 STREAM_ENABLED 时为空转）
        streamEventPublisher.publishTrack(userId, eventId, type, event.getTargetType(), event.getTargetId(),
                event.getPage(), event.getDurationMs(), event.getSessionId());
        //⑤ 内存累加器
        FeatureAcc acc = cache.computeIfAbsent(userId, key -> new FeatureAcc());
        acc.total.incrementAndGet();
        switch (type) {
            case "click" -> acc.click.incrementAndGet();
            case "like" -> acc.like.incrementAndGet();
            case "favorite" -> acc.favorite.incrementAndGet();
            case "share" -> acc.share.incrementAndGet();
            case "stay" -> {
                acc.stayCnt.incrementAndGet();
                acc.staySumMs.addAndGet(duration);
            }
            default -> {
                // pageview / impression 只计入总量
            }
        }
        if (event.getTargetType() != null) {
            acc.targetCount.computeIfAbsent(event.getTargetType(), key -> new AtomicInteger()).incrementAndGet();
        }
        if (event.getPage() != null) {
            acc.pageCount.computeIfAbsent(event.getPage(), key -> new AtomicInteger()).incrementAndGet();
        }
    }

    @Override
    public UserProfileView profile(Long userId) {
        if (userId == null) {
            return new UserProfileView();
        }
        FeatureAcc acc = cache.get(userId);
        if (acc != null) {
            UserProfileView view = buildView(userId, acc);
            view.setRealtime(true);
            view.setSnapshotTime(LocalDateTime.now());
            return view;
        }
        try {
            return userProfileRepository.findByUserId(userId)
                    .map(this::toView)
                    .orElseGet(() -> emptyView(userId));
        } catch (Exception e) {
            log.warn("[TRACK] 画像快照查询失败 user={} reason={}", userId, e.getMessage());
            return emptyView(userId);
        }
    }

    @Override
    public List<TrackEvent> recentEvents(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        try {
            return trackEventRepository.findTop20ByUserIdOrderByIdDesc(userId);
        } catch (Exception e) {
            log.warn("[TRACK] 埋点明细查询失败 user={} reason={}", userId, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 每 5 分钟把内存画像快照落库。
     *
     * <p>fixedDelay：等上一轮真正结束后再计时，避免 DB 抖动导致任务堆叠；
     * initialDelay 留 60 秒，让应用启动与连接池预热完成。</p>
     *
     * <p>整体 try-catch 是 PPT 明确要求的工程底线：异常一旦抛到调度层，
     * 默认单线程调度器会被终止，后续任务不再触发。</p>
     */
    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    public void flushSnapshot() {
        try {
            if (cache.isEmpty()) {
                return;
            }
            Map<Long, UserProfile> existing = userProfileRepository.findAll().stream()
                    .collect(Collectors.toMap(UserProfile::getUserId, profile -> profile, (a, b) -> a));
            LocalDateTime now = LocalDateTime.now();
            int saved = 0;
            for (Map.Entry<Long, FeatureAcc> entry : cache.entrySet()) {
                UserProfile profile = existing.getOrDefault(entry.getKey(), new UserProfile());
                profile.setUserId(entry.getKey());
                fillEntity(profile, entry.getValue(), now);
                userProfileRepository.save(profile);
                saved++;
            }
            log.info("[TRACK] 画像快照落库完成，用户数={}", saved);
        } catch (Exception e) {
            // 绝不上抛：保护调度线程，下一轮继续执行
            log.error("[TRACK] 画像快照落库异常（已捕获，不影响后续调度）", e);
        }
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    private int normalizeDuration(String type, Integer durationMs) {
        if (!"stay".equals(type) || durationMs == null) {
            return 0;
        }
        int value = Math.max(0, durationMs);
        return Math.min(value, MAX_STAY_MS);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private UserProfileView buildView(Long userId, FeatureAcc acc) {
        UserProfileView view = new UserProfileView();
        view.setUserId(userId);
        view.setEventTotal(acc.total.get());
        view.setClickCnt(acc.click.get());
        view.setLikeCnt(acc.like.get());
        view.setFavoriteCnt(acc.favorite.get());
        view.setShareCnt(acc.share.get());
        view.setStayCnt(acc.stayCnt.get());
        long avgStay = acc.avgStayMs();
        view.setAvgStayMs(avgStay);
        view.setHotTargetType(acc.topKey(acc.targetCount));
        view.setHotPage(acc.topKey(acc.pageCount));
        view.setActiveLevel(judgeLevel(acc.total.get()));
        List<String> tags = buildTags(acc, avgStay);
        view.setTags(tags);
        view.setInterestTags(String.join(",", tags));
        return view;
    }

    private UserProfileView toView(UserProfile profile) {
        UserProfileView view = new UserProfileView();
        view.setUserId(profile.getUserId());
        view.setEventTotal(profile.getEventTotal());
        view.setClickCnt(profile.getClickCnt());
        view.setLikeCnt(profile.getLikeCnt());
        view.setFavoriteCnt(profile.getFavoriteCnt());
        view.setShareCnt(profile.getShareCnt());
        view.setStayCnt(profile.getStayCnt());
        view.setAvgStayMs(profile.getAvgStayMs());
        view.setHotTargetType(profile.getHotTargetType());
        view.setHotPage(profile.getHotPage());
        view.setActiveLevel(profile.getActiveLevel());
        view.setInterestTags(profile.getInterestTags());
        if (profile.getInterestTags() != null && !profile.getInterestTags().isBlank()) {
            view.setTags(List.of(profile.getInterestTags().split(",")));
        }
        view.setSnapshotTime(profile.getSnapshotTime());
        view.setRealtime(false);
        return view;
    }

    private UserProfileView emptyView(Long userId) {
        UserProfileView view = new UserProfileView();
        view.setUserId(userId);
        view.setEventTotal(0L);
        view.setClickCnt(0L);
        view.setLikeCnt(0L);
        view.setFavoriteCnt(0L);
        view.setShareCnt(0L);
        view.setStayCnt(0L);
        view.setAvgStayMs(0L);
        view.setActiveLevel("低活跃");
        view.setTags(new ArrayList<>());
        view.setInterestTags("");
        view.setRealtime(false);
        return view;
    }

    private void fillEntity(UserProfile profile, FeatureAcc acc, LocalDateTime now) {
        long avgStay = acc.avgStayMs();
        List<String> tags = buildTags(acc, avgStay);
        profile.setEventTotal(acc.total.get());
        profile.setClickCnt(acc.click.get());
        profile.setLikeCnt(acc.like.get());
        profile.setFavoriteCnt(acc.favorite.get());
        profile.setShareCnt(acc.share.get());
        profile.setStayCnt(acc.stayCnt.get());
        profile.setStayTotalMs(acc.staySumMs.get());
        profile.setAvgStayMs(avgStay);
        profile.setHotTargetType(acc.topKey(acc.targetCount));
        profile.setHotPage(acc.topKey(acc.pageCount));
        profile.setActiveLevel(judgeLevel(acc.total.get()));
        profile.setInterestTags(String.join(",", tags));
        profile.setSnapshotTime(now);
    }

    /** 活跃度分级：阈值直接写死，便于答辩时口述规则 */
    private String judgeLevel(long total) {
        if (total >= 50) {
            return "高活跃";
        }
        if (total >= 15) {
            return "中活跃";
        }
        return "低活跃";
    }

    private List<String> buildTags(FeatureAcc acc, long avgStayMs) {
        List<String> tags = new ArrayList<>();
        if (acc.like.get() >= 5) {
            tags.add("互动型");
        }
        if (acc.favorite.get() >= 3) {
            tags.add("内容沉淀型");
        }
        if (acc.share.get() >= 2) {
            tags.add("传播型");
        }
        if (acc.stayCnt.get() > 0) {
            if (avgStayMs >= 30_000L) {
                tags.add("深度浏览");
            } else if (avgStayMs < 5_000L) {
                tags.add("浅层浏览");
            }
        }
        String hot = acc.topKey(acc.targetCount);
        if ("repair".equals(hot) || "order".equals(hot)) {
            tags.add("报修高频");
        }
        if ("knowledge".equals(hot)) {
            tags.add("知识库常客");
        }
        if (tags.isEmpty()) {
            tags.add("普通");
        }
        return tags;
    }

    /** 内存实时累加器：全部用原子类，保证多线程并发上报不丢数 */
    static final class FeatureAcc {

        final AtomicLong total = new AtomicLong();
        final AtomicLong click = new AtomicLong();
        final AtomicLong like = new AtomicLong();
        final AtomicLong favorite = new AtomicLong();
        final AtomicLong share = new AtomicLong();
        final AtomicLong stayCnt = new AtomicLong();
        final AtomicLong staySumMs = new AtomicLong();
        final ConcurrentHashMap<String, AtomicInteger> targetCount = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, AtomicInteger> pageCount = new ConcurrentHashMap<>();

        static FeatureAcc of(UserProfile profile) {
            FeatureAcc acc = new FeatureAcc();
            acc.total.set(profile.getEventTotal() == null ? 0 : profile.getEventTotal());
            acc.click.set(profile.getClickCnt() == null ? 0 : profile.getClickCnt());
            acc.like.set(profile.getLikeCnt() == null ? 0 : profile.getLikeCnt());
            acc.favorite.set(profile.getFavoriteCnt() == null ? 0 : profile.getFavoriteCnt());
            acc.share.set(profile.getShareCnt() == null ? 0 : profile.getShareCnt());
            acc.stayCnt.set(profile.getStayCnt() == null ? 0 : profile.getStayCnt());
            acc.staySumMs.set(profile.getStayTotalMs() == null ? 0 : profile.getStayTotalMs());
            if (profile.getHotTargetType() != null) {
                acc.targetCount.put(profile.getHotTargetType(), new AtomicInteger(1));
            }
            if (profile.getHotPage() != null) {
                acc.pageCount.put(profile.getHotPage(), new AtomicInteger(1));
            }
            return acc;
        }

        /** 平均停留 = 总时长 / 样本数；不足 1.5 秒的停留已在前端过滤，不会进到这里 */
        long avgStayMs() {
            long count = stayCnt.get();
            return count == 0 ? 0 : staySumMs.get() / count;
        }

        String topKey(ConcurrentHashMap<String, AtomicInteger> counter) {
            return counter.entrySet().stream()
                    .max(Comparator.comparingInt(entry -> entry.getValue().get()))
                    .map(Map.Entry::getKey)
                    .orElse(null);
        }
    }
}
