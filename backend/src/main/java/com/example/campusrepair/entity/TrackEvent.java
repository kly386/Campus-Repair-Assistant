package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户行为埋点明细实体
 *
 * @Description 一条行为一行，只追加不修改。userId 由服务端从登录态（AuthContext）读取，
 *              不接受前端传入，避免伪造他人行为；eventTime 同样以服务端时间为准。
 *              对应 track_event 表，建表脚本见 docs/sql/track-profile.sql。
 * @Author 课程作业（任务2：埋点采集 + 实时特征）
 * @Date 2026-12-01
 * @Version 1.0
 */
@Entity
@Table(name = "track_event")
@Data
public class TrackEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 用户ID（服务端写入） */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 事件类型：pageview/impression/click/like/favorite/share/stay */
    @Column(name = "event_type", nullable = false, length = 20)
    private String eventType;

    /** 对象类型：page/order/knowledge/repair */
    @Column(name = "target_type", length = 20)
    private String targetType;

    /** 对象ID */
    @Column(name = "target_id")
    private Long targetId;

    /** 页面路由 */
    @Column(name = "page", length = 100)
    private String page;

    /** 停留时长（毫秒），非 stay 事件为 0 */
    @Column(name = "duration_ms", nullable = false)
    private Integer durationMs;

    /** 前端会话ID */
    @Column(name = "session_id", length = 64)
    private String sessionId;

    /** 事件发生时间（服务端时间） */
    @Column(name = "event_time", nullable = false)
    private LocalDateTime eventTime;

    @Column(name = "gmt_create", insertable = false, updatable = false)
    private LocalDateTime gmtCreate;
}
