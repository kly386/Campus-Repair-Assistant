package com.example.campusrepair.service;

import com.example.campusrepair.entity.Assignment;
import com.example.campusrepair.entity.RepairOrder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 调度 Agent 服务接口
 *
 * @Description 自动派单、冲突检测、改约的核心调度能力定义
 * @Author 开璐瑶
 * @Date 2026-11-17
 * @Version 1.0
 */
public interface DispatchService {

    /**
     * 对单张工单执行自动派单
     *
     * @param orderId 工单ID
     * @return 派单成功时返回中选记录；候选不足或竞争失败返回 null（调用方需给出提示）
     */
    Assignment autoAssign(Long orderId);

    /**
     * 自动派单（可排除指定师傅）。超时改派时排除原师傅，避免释放后又原地派回同一个人。
     *
     * @param orderId          工单ID
     * @param excludedWorkerId 需要排除的师傅ID，null 表示不排除
     * @return 中选记录；候选不足或竞争失败返回 null
     */
    Assignment autoAssign(Long orderId, Long excludedWorkerId);

    /**
     * 定时任务入口：扫描 ASSIGNED 但超时未接单的工单，释放原派单后重新自动派单。
     * 单条工单的释放用条件 UPDATE 保证幂等与集群防重；重派失败则留在 SUBMITTED 待派池。
     *
     * @param timeoutMinutes 超时阈值（分钟）
     * @return 成功改派的数量
     */
    int reassignTimedOutOrders(int timeoutMinutes);

    /**
     * 对所有待派单（SUBMITTED 且无师傅）工单批量自动派单
     *
     * @return 每张工单的派单结果（value=true 表示成功）
     */
    List<BatchResult> batchAutoAssign();

    /**
     * 人工干预派单：管理员直接指定师傅，跳过自动评分但仍执行排班/冲突校验。
     *
     * @param orderId  工单ID
     * @param workerId 指定师傅ID
     * @param reason   指派原因（写入审计）
     * @return 派单成功记录
     */
    Assignment manualAssign(Long orderId, Long workerId, String reason);

    /**
     * 人工派单候选：列出全部在职师傅及其目标时段可用性，供管理员在指定师傅弹窗中选择。
     *
     * @param orderId 工单ID
     * @return 候选师傅列表（可用的排在前面）
     */
    List<ManualCandidate> manualCandidates(Long orderId);

    /**
     * 学生/师傅/管理员改约：校验目标时段冲突，更新预约时间并迁移排班负载；
     * 原工单有师傅时保留师傅并回到 ASSIGNED，无师傅时回到 SUBMITTED 并重新自动派单。
     *
     * @param orderId  工单ID
     * @param newTime  新预约时间
     * @return 更新后的工单
     */
    RepairOrder reschedule(Long orderId, LocalDateTime newTime);

    /**
     * 查询工单的派单决策记录（审计）
     *
     * @param orderId 工单ID
     * @return 派单记录列表
     */
    List<Assignment> findAssignments(Long orderId);

    /**
     * 批量派单结果
     */
    record BatchResult(Long orderId, boolean success, Long workerId, String message) {
    }

    /**
     * 人工派单候选师傅。
     *
     * @param available       目标时段是否可派
     * @param specialtyMatch  专长是否覆盖工单类别（不匹配仍允许管理员强制指派）
     * @param reason          可用/不可用原因
     */
    record ManualCandidate(Long workerId, String workerName, boolean specialtyMatch,
                           boolean available, String reason,
                           Integer curOrders, Integer maxOrders, String area) {
    }
}
