package com.example.stream;

import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.StateTtlConfig;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.time.Time;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户画像实时特征聚合：按 userId 分组，用 ValueState 累加各类行为计数。
 *
 * <p>每条埋点进来就更新状态并输出最新画像，实现「边来边算」的实时特征计算；
 * 与后端 TrackServiceImpl 里的内存累加逻辑等价，只是把计算搬到了 Flink。</p>
 */
public class ProfileProcessFunction extends KeyedProcessFunction<Long, TrackEvent, UserProfileRow> {

    private static final long serialVersionUID = 1L;

    /** 单条停留时长上限 30 分钟，与后端一致，避免后台挂机产生离谱数值 */
    private static final int MAX_STAY_MS = 30 * 60 * 1000;

    private transient ValueState<ProfileAcc> accState;

    /** 已处理事件ID的短期去重集合，24 小时自动过期，避免状态无限膨胀 */
    private transient MapState<String, Boolean> seenEvents;

    @Override
    public void open(Configuration parameters) {
        accState = getRuntimeContext().getState(
                new ValueStateDescriptor<>("profile-acc", ProfileAcc.class));
        MapStateDescriptor<String, Boolean> seenDescriptor =
                new MapStateDescriptor<>("seen-track-events", String.class, Boolean.class);
        seenDescriptor.enableTimeToLive(StateTtlConfig.newBuilder(Time.hours(24))
                .setUpdateType(StateTtlConfig.UpdateType.OnCreateAndWrite)
                .setStateVisibility(StateTtlConfig.StateVisibility.NeverReturnExpired)
                .build());
        seenEvents = getRuntimeContext().getMapState(seenDescriptor);
    }
      //幂等去重，已处理的 `eventId` 直接返回
    @Override
    public void processElement(TrackEvent event, Context ctx, Collector<UserProfileRow> out) throws Exception {
        String eventId = event.eventId == null ? null : event.eventId.trim();
        if (eventId != null && !eventId.isEmpty() && seenEvents.contains(eventId)) {
            return;
        }
         //总量与分类累加
        ProfileAcc acc = accState.value();
        if (acc == null) {
            acc = new ProfileAcc();
        }

        acc.total++;
        String type = event.eventType == null ? "" : event.eventType.toLowerCase();
        switch (type) {
            case "click" -> acc.click++;
            case "like" -> acc.like++;
            case "favorite" -> acc.favorite++;
            case "share" -> acc.share++;
            case "stay" -> {
                acc.stayCnt++;
                acc.staySumMs += Math.min(Math.max(0, event.durationMs), MAX_STAY_MS);
            }
            default -> {
                // pageview / impression 只计入总量
            }
        }
        // 维度统计 用于计算最常交互对象和最常访问页面
        if (event.targetType != null && !event.targetType.isEmpty()) {
            acc.targetCount.merge(event.targetType, 1L, Long::sum);
        }
        if (event.page != null && !event.page.isEmpty()) {
            acc.pageCount.merge(event.page, 1L, Long::sum);
        }
        //状态更新和输出
        accState.update(acc);
        if (eventId != null && !eventId.isEmpty()) {
            seenEvents.put(eventId, true);
        }
        out.collect(toRow(event.userId, acc));
    }
     //结果组装 计算平均停留、最热对象/页面、活跃度、兴趣标签
    private UserProfileRow toRow(Long userId, ProfileAcc acc) {
        UserProfileRow row = new UserProfileRow();
        row.userId = userId;
        row.eventTotal = acc.total;
        row.clickCnt = acc.click;
        row.likeCnt = acc.like;
        row.favoriteCnt = acc.favorite;
        row.shareCnt = acc.share;
        row.stayCnt = acc.stayCnt;
        row.stayTotalMs = acc.staySumMs;
        row.avgStayMs = acc.stayCnt == 0 ? 0 : acc.staySumMs / acc.stayCnt;
        row.hotTargetType = topKey(acc.targetCount);
        row.hotPage = topKey(acc.pageCount);
        row.activeLevel = judgeLevel(acc.total);
        row.interestTags = String.join(",", buildTags(acc, row.avgStayMs));
        return row;
    }

    /** 活跃度分级：阈值与后端 TrackServiceImpl 保持一致 */
    private String judgeLevel(long total) {
        if (total >= 50) {
            return "高活跃";
        }
        if (total >= 15) {
            return "中活跃";
        }
        return "低活跃";
    }
   //兴趣标签规则
    private List<String> buildTags(ProfileAcc acc, long avgStayMs) {
        List<String> tags = new ArrayList<>();
        if (acc.like >= 5) {
            tags.add("互动型");
        }
        if (acc.favorite >= 3) {
            tags.add("内容沉淀型");
        }
        if (acc.share >= 2) {
            tags.add("传播型");
        }
        if (acc.stayCnt > 0) {
            if (avgStayMs >= 30_000L) {
                tags.add("深度浏览");
            } else if (avgStayMs < 5_000L) {
                tags.add("浅层浏览");
            }
        }
        String hot = topKey(acc.targetCount);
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

    private String topKey(Map<String, Long> counter) {
        return counter.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    /** 每个用户一份的累加器状态（Flink 状态，随作业重启可恢复） */
    public static class ProfileAcc implements Serializable {

        private static final long serialVersionUID = 1L;

        public long total;
        public long click;
        public long like;
        public long favorite;
        public long share;
        public long stayCnt;
        public long staySumMs;
        public Map<String, Long> targetCount = new HashMap<>();
        public Map<String, Long> pageCount = new HashMap<>();
    }
}
