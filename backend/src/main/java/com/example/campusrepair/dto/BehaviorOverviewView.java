package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 行为分析总览。
 *
 * <p>管理端「行为分析」页的数据源：行为趋势、页面/资源热度、活跃用户、
 * 兴趣标签分布与事件类型占比，全部由 track_event / user_profile 旁路聚合得到，
 * 不修改任何业务数据。</p>
 */
@Data
public class BehaviorOverviewView {

    private int days;

    private long totalEvents;

    private long todayEvents;

    private long activeUsers;

    private long clickCnt;

    private long likeCnt;

    private long favoriteCnt;

    private long shareCnt;

    private long stayCnt;

    private long avgStayMs;

    private List<DailyStat> daily = new ArrayList<>();

    private List<TypeStat> typeStats = new ArrayList<>();

    private List<PageStat> topPages = new ArrayList<>();

    private List<TargetStat> topTargets = new ArrayList<>();

    private List<UserStat> topUsers = new ArrayList<>();

    private List<TagStat> topTags = new ArrayList<>();

    @Data
    @AllArgsConstructor
    public static class DailyStat {
        private String day;
        private long events;
        private long users;
    }

    @Data
    @AllArgsConstructor
    public static class TypeStat {
        private String eventType;
        private long count;
    }

    @Data
    @AllArgsConstructor
    public static class PageStat {
        private String page;
        private long count;
        private long users;
    }

    @Data
    @AllArgsConstructor
    public static class TargetStat {
        private String targetType;
        private Long targetId;
        private String label;
        private long count;
        private long users;
    }

    @Data
    @AllArgsConstructor
    public static class UserStat {
        private Long userId;
        private String username;
        private long total;
        private long clickCnt;
        private long likeCnt;
        private long favoriteCnt;
        private long shareCnt;
        private String activeLevel;
        private String interestTags;
    }

    @Data
    @AllArgsConstructor
    public static class TagStat {
        private String tag;
        private long count;
    }
}
