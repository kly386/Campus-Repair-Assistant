package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户画像快照实体
 *
 * @Description 由定时任务每 5 分钟把内存累加器刷入，只作为「持久化留档 + 重启后的基线」，
 *              在线查询优先读内存，见 TrackServiceImpl#profile。对应 user_profile 表。
 * @Author 课程作业（任务2：埋点采集 + 实时特征）
 * @Date 2026-12-01
 * @Version 1.0
 */
@Entity
@Table(name = "user_profile")
@Data
public class UserProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "event_total", nullable = false)
    private Long eventTotal;

    @Column(name = "click_cnt", nullable = false)
    private Long clickCnt;

    @Column(name = "like_cnt", nullable = false)
    private Long likeCnt;

    @Column(name = "favorite_cnt", nullable = false)
    private Long favoriteCnt;

    @Column(name = "share_cnt", nullable = false)
    private Long shareCnt;

    @Column(name = "stay_cnt", nullable = false)
    private Long stayCnt;

    @Column(name = "stay_total_ms", nullable = false)
    private Long stayTotalMs;

    @Column(name = "avg_stay_ms", nullable = false)
    private Long avgStayMs;

    @Column(name = "hot_target_type", length = 20)
    private String hotTargetType;

    @Column(name = "hot_page", length = 100)
    private String hotPage;

    @Column(name = "active_level", nullable = false, length = 10)
    private String activeLevel;

    @Column(name = "interest_tags", length = 200)
    private String interestTags;

    @Column(name = "snapshot_time")
    private LocalDateTime snapshotTime;

    @Column(name = "gmt_create", insertable = false, updatable = false)
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified", insertable = false, updatable = false)
    private LocalDateTime gmtModified;
}
