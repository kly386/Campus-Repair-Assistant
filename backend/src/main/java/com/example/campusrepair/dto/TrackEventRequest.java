package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 埋点上报请求体
 *
 * @Description 故意不包含 userId / eventTime：这两项一律由服务端决定，
 *              前端传入的值会被忽略，避免伪造他人行为或篡改时间。
 * @Author 课程作业（任务2）
 * @Date 2026-12-01
 */
@Data
public class TrackEventRequest {

    /** 事件唯一ID（前端生成、用于 Kafka/Flink 幂等去重；不传时由服务端生成） */
    @Size(max = 64, message = "事件标识过长")
    private String eventId;

    /** pageview/impression/click/like/favorite/share/stay */
    @NotBlank(message = "事件类型不能为空")
    @Size(max = 20, message = "事件类型过长")
    private String eventType;

    /** page/order/knowledge/repair */
    @Size(max = 20, message = "对象类型过长")
    private String targetType;

    private Long targetId;

    @Size(max = 100, message = "页面标识过长")
    private String page;

    /** 停留时长（毫秒），仅 stay 事件有意义 */
    private Integer durationMs;

    @Size(max = 64, message = "会话标识过长")
    private String sessionId;
}
