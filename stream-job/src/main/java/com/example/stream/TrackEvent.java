package com.example.stream;

import java.io.Serializable;

/**
 * 用户行为埋点事件（Flink 输入 POJO）。
 *
 * <p>对应后端 TrackServiceImpl 上报的埋点：点击/点赞/收藏/分享/停留时长等。
 * 字段与后端发布到 Kafka 的 JSON 一一对应（不含服务端才有的 id / gmt_create）。</p>
 */
public class TrackEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    public String eventId;     // 事件唯一ID（用于幂等去重）
    public Long userId;        // 用户ID（服务端从登录态写入）
    public String eventType;   // 事件类型: pageview/impression/click/like/favorite/share/stay
    public String targetType;  // 对象类型: page/order/knowledge/repair
    public Long targetId;      // 对象ID
    public String page;        // 页面路由
    public int durationMs;     // 停留时长(毫秒)，非 stay 事件为 0
    public String sessionId;   // 会话ID
    public String eventTime;   // 事件发生时间

    public TrackEvent() {
    }
}
