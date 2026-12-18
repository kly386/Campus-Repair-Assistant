package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 文档入库任务心跳与恢复配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.kb.task")
public class KbIngestionTaskProperties {

    /** 超过该时间未更新 heartbeat 视为失活（毫秒） */
    private long heartbeatTimeoutMs = 300000L;

    /** 是否开启启动后/周期恢复扫描 */
    private boolean recoveryEnabled = true;

    /** 启动后首次扫描延迟（毫秒） */
    private long recoveryInitialDelayMs = 10000L;

    /** 恢复扫描间隔（毫秒） */
    private long recoveryFixedDelayMs = 60000L;

    /** 是否开启向量清理补偿任务调度 */
    private boolean cleanupEnabled = true;

    /** 启动后首次清理扫描延迟（毫秒） */
    private long cleanupInitialDelayMs = 15000L;

    /** 清理扫描间隔（毫秒） */
    private long cleanupFixedDelayMs = 30000L;

    /** 单次清理扫描最多处理任务数 */
    private int cleanupBatchSize = 20;
}
