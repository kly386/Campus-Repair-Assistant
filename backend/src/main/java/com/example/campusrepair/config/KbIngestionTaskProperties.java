package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 文档入库任务心跳与恢复配置。
 *
 * <p>为入库管道的兜底调度提供参数：KbIngestionTaskRecoveryJob 用 heartbeatTimeoutMs 判断
 * kb_ingestion_task 是否失活（WAITING/PROCESSING 卡死），KbVectorCleanupJob 用 cleanup* 配置
 * 周期重试 kb_vector_cleanup_task（停用/删除文档后派生向量的清理）。
 * 所有字段均可被 app.kb.task.* 前缀的配置项覆盖，关闭对应开关即停掉相关调度。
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
