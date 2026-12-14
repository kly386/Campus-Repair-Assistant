package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.Assignment;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.entity.WorkerSchedule;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.AssignmentRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.repository.WorkerScheduleRepository;
import com.example.campusrepair.repository.WorkerSpecialtyRepository;
import com.example.campusrepair.search.service.SearchSyncService;
import com.example.campusrepair.service.DispatchService;
import com.example.campusrepair.service.DispatchWeightService;
import com.example.campusrepair.service.DispatchWeightService.DispatchWeights;
import com.example.campusrepair.service.OrderProgressService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 调度 Agent 服务实现
 *
 * @Description 自动派单评分模型（默认 专长 40 + 负载均衡 30 + 区域就近 20 + 紧急加权 10，
 *              四项权重可来自 system_config 且修改后下一次派单立即生效），
 *              冲突检测（排班状态/饱和度/同时刻活单三重校验），
 *              原子抢单（数据库行级条件裁决并发），改约（冲突校验 + 负载迁移）
 * @Author 开璐瑶
 * @Date 2026-11-17
 * @Version 1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchServiceImpl implements DispatchService {

    private final RepairOrderRepository repairOrderRepository;
    private final WorkerScheduleRepository workerScheduleRepository;
    private final WorkerSpecialtyRepository workerSpecialtyRepository;
    private final AssignmentRepository assignmentRepository;
    private final UserRepository userRepository;
    private final OrderProgressService orderProgressService;
    private final SearchSyncService searchSyncService;
    private final DispatchWeightService dispatchWeightService;

    /** 派单失败即视为终态，不再参与冲突判定的工单状态 */
    private static final List<String> CLOSED_STATUSES = List.of("COMPLETED", "CANCELLED", "REJECTED");

    /** 允许改约的状态：待派单、已派单、已改约（再次调整） */
    private static final Set<String> RESCHEDULABLE_STATUSES = Set.of("SUBMITTED", "ASSIGNED", "RESCHEDULED");

    @Override
    @Transactional
    public Assignment autoAssign(Long orderId) {
        return autoAssign(orderId, null);
    }

    @Override
    @Transactional
    public Assignment autoAssign(Long orderId, Long excludedWorkerId) {
        RepairOrder order = repairOrderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("工单不存在: " + orderId));
        if (order.getWorkerId() != null || !"SUBMITTED".equals(order.getStatus())) {
            // 业务校验失败：返回 400 + 明确原因，避免被全局兜底异常处理成 500「服务器开小差了」
            throw AuthException.badRequest("工单当前状态不可派单: status=" + order.getStatus()
                    + ", workerId=" + order.getWorkerId(), ErrorCode.ORDER_STATE_INVALID, null);
        }

        // 每次派单只读取一次配置：改完 system_config 后下一次派单立即生效，且不会按候选重复查库
        DispatchWeights weights = dispatchWeightService.current();
        List<Candidate> candidates = collectCandidates(order, excludedWorkerId, weights);
        List<Assignment> failedRecords = new ArrayList<>();
        Assignment chosen = null;
        for (Candidate c : candidates) {
            // 逐个尝试：赢家经 claimOrder 原子落库，输家（并发竞争/负载被抢）留痕后继续下一候选
            int claimed = repairOrderRepository.claimOrder(orderId, c.workerId, c.score, c.reason);
            Assignment record = buildRecord(orderId, c, claimed == 1);
            assignmentRepository.save(record);
            if (claimed == 1) {
                chosen = record;
                chosen.setIsSuccess(true);
                // claimOrder 是 JPQL 批量 UPDATE，不触发 Hibernate 事件；
                // 事务提交后按主键回查并同步 ES，避免搜索结果里的工单状态停留在 SUBMITTED。
                searchSyncService.syncOrderAfterCommit(orderId);
                // 命中排班负载 +1（失败说明恰好并发饱和，工单已指派但负载记为 0 容忍微小偏差）
                workerScheduleRepository.incrementCurOrders(c.scheduleId());
                // 派单也是 SUBMITTED → ASSIGNED 状态变更，必须写入统一进度日志并通知双方
                orderProgressService.recordAssignment(orderId, c.workerId, c.reason,
                        "assignment:" + record.getId());
                break;
            }
            failedRecords.add(record);
        }
        if (chosen == null) {
            // 全部候选竞争失败或无候选：返回 400 提示改约或手工派单，而不是 500
            throw AuthException.badRequest(
                    "自动派单失败：候选师傅均不可用或竞争落败，请尝试改约时间或手工派单",
                    ErrorCode.ORDER_STATE_INVALID, null);
        }
        return chosen;
    }

    /**
     * 定时任务真正干活的方法：超时未接单 → 释放 → 回滚排班负载 → 排除原师傅重新派单。
     *
     * <p>整个方法一个事务：要么一单完整改派，要么整批回滚。单条工单用条件 UPDATE 抢释放权，
     * 保证集群双节点同时触发时也只处理一次（课件第 19 页坑 2）。</p>
     */
    @Override
    @Transactional
    public int reassignTimedOutOrders(int timeoutMinutes) {
        if (timeoutMinutes <= 0) {
            throw new IllegalArgumentException("超时阈值必须大于 0 分钟");
        }
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(timeoutMinutes);
        List<RepairOrder> timedOut = repairOrderRepository.findTimedOutAssignedOrders(deadline);
        int released = 0;
        int reassigned = 0;

        for (RepairOrder order : timedOut) {
            Long oldWorkerId = order.getWorkerId();
            // 1) 原子释放：条件不匹配（已被接单/已被别的节点改派）就跳过，影响行数=0
            int changed = repairOrderRepository.releaseTimedOutAssignment(
                    order.getId(), oldWorkerId, deadline);
            if (changed == 0) {
                log.debug("[定时改派] 工单#{} 已被其他操作处理，跳过", order.getId());
                continue;
            }
            released++;

            // 释放也是 JPQL 批量 UPDATE，同样要在提交后补一次 ES 同步；
            // 即使后续重派失败，ES 里也应立刻反映“回到 SUBMITTED 待派池”。
            searchSyncService.syncOrderAfterCommit(order.getId());

            // 2) 原师傅没接单，把当初派单时 +1 的排班负载还回去，避免容量被虚占
            Slot oldSlot = toSlot(order.getAppointmentTime());
            if (oldSlot != null) {
                workerScheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(
                                oldWorkerId, oldSlot.date(), oldSlot.name())
                        .ifPresent(s -> workerScheduleRepository.decrementCurOrders(s.getId()));
            }

            // 3) 排除原师傅重新走一遍完整的评分+冲突检测派单流程
            try {
                Assignment a = autoAssign(order.getId(), oldWorkerId);
                if (a != null) {
                    reassigned++;
                    log.info("[定时改派] 工单#{} 原师傅#{} 超时未接单，已改派给师傅#{}（{}）",
                            order.getId(), oldWorkerId, a.getWorkerId(), a.getAssignReason());
                }
            } catch (Exception e) {
                // 重派失败不回滚释放：工单回到 SUBMITTED 待派池，人工批量派单仍可兜底
                log.warn("[定时改派] 工单#{} 已释放但重派失败，留待派池：{}", order.getId(), e.getMessage());
            }
        }
        log.info("[定时改派] 扫描截止={} 超时{}单 释放{}单 重派成功{}单",
                deadline, timedOut.size(), released, reassigned);
        return reassigned;
    }

    @Override
    @Transactional
    public List<BatchResult> batchAutoAssign() {
        List<RepairOrder> pending = repairOrderRepository
                .findByWorkerIdIsNullAndStatusOrderByEmergencyLevelDescIdAsc("SUBMITTED");
        List<BatchResult> results = new ArrayList<>();
        for (RepairOrder order : pending) {
            try {
                Assignment a = autoAssign(order.getId());
                results.add(new BatchResult(order.getId(), true, a.getWorkerId(), a.getAssignReason()));
            } catch (Exception e) {
                results.add(new BatchResult(order.getId(), false, null, e.getMessage()));
            }
        }
        return results;
    }

    @Override
    @Transactional
    public Assignment manualAssign(Long orderId, Long workerId, String reason) {
        if (workerId == null) {
            throw AuthException.badRequest("请选择要指派的师傅");
        }
        RepairOrder order = repairOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AuthException.badRequest("工单不存在: " + orderId));
        if (Boolean.TRUE.equals(order.getIsDeleted())) {
            throw AuthException.badRequest("工单不存在或已删除");
        }
        if (order.getWorkerId() != null || !"SUBMITTED".equals(order.getStatus())) {
            throw AuthException.badRequest("工单当前状态不可手工派单: status=" + order.getStatus()
                    + ", workerId=" + order.getWorkerId(), ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        User worker = userRepository.findByIdAndIsDeleted(workerId, 0)
                .orElseThrow(() -> AuthException.badRequest("师傅不存在: " + workerId));
        if (!"WORKER".equalsIgnoreCase(worker.getRole())
                || !"ACTIVE".equalsIgnoreCase(worker.getStatus())) {
            throw AuthException.badRequest("用户 #" + workerId + " 不是可接单的维修师傅",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }

        LocalDateTime appointmentTime = order.getAppointmentTime();
        Slot slot = toSlot(appointmentTime);
        if (slot == null) {
            throw AuthException.badRequest("工单缺少有效预约时间，无法派单",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        WorkerSchedule target = workerScheduleRepository
                .findByWorkerIdAndWorkDateAndTimeSlot(workerId, slot.date(), slot.name())
                .orElseThrow(() -> AuthException.badRequest("师傅在该时段无排班，无法派单",
                        ErrorCode.ORDER_STATE_INVALID, "ORDER"));
        if (!"FREE".equals(target.getStatus())) {
            throw AuthException.badRequest("师傅在该时段状态为" + target.getStatus() + "，无法派单",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        if (target.getCurOrders() >= target.getMaxOrders()) {
            throw AuthException.badRequest("师傅在该时段已饱和，无法派单",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        List<RepairOrder> conflicts = repairOrderRepository.findWorkerConflictsExcludingOrder(
                workerId, appointmentTime.minusHours(1), appointmentTime.plusHours(1),
                CLOSED_STATUSES, orderId);
        if (!conflicts.isEmpty()) {
            throw AuthException.badRequest("派单冲突：该师傅在目标时段前后 1 小时内已有 "
                    + conflicts.size() + " 张活单（最近：" + conflicts.get(0).getOrderNo() + "）",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }

        boolean specialtyMatch = hasSpecialty(workerId, order.getCategoryId());
        StringBuilder reasonText = new StringBuilder("人工指定: ")
                .append(StringUtils.hasText(reason) ? reason.trim() : "管理员手工派单");
        if (!specialtyMatch) {
            reasonText.append("（专长不匹配，管理员强制指派）");
        }
        String assignReason = truncate(reasonText.toString(), 200);

        // 与自动派单共用同一条原子抢单 SQL：即使管理员双击或多端同时操作，也只有一次能成功。
        int claimed = repairOrderRepository.claimOrder(orderId, workerId, BigDecimal.ZERO, assignReason);
        if (claimed != 1) {
            throw AuthException.badRequest("工单已被其他操作处理，请刷新后重试",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        int loadChanged = workerScheduleRepository.incrementCurOrders(target.getId());
        if (loadChanged == 0) {
            log.warn("[手工派单] 工单#{} 已指派给师傅#{}，但排班负载递增失败（并发饱和）", orderId, workerId);
        }

        Assignment record = new Assignment();
        record.setOrderId(orderId);
        record.setWorkerId(workerId);
        record.setAssignScore(BigDecimal.ZERO);
        record.setAssignReason(assignReason);
        record.setIsSuccess(true);
        LocalDateTime now = LocalDateTime.now();
        record.setGmtCreate(now);
        record.setGmtModified(now);
        assignmentRepository.save(record);

        searchSyncService.syncOrderAfterCommit(orderId);
        orderProgressService.recordAssignment(orderId, workerId, assignReason,
                "assignment:" + record.getId());
        log.info("[手工派单] 工单#{} 已由管理员指派给师傅#{}（{}）", orderId, workerId, assignReason);
        return record;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ManualCandidate> manualCandidates(Long orderId) {
        RepairOrder order = repairOrderRepository.findById(orderId)
                .filter(item -> !Boolean.TRUE.equals(item.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("工单不存在: " + orderId));
        if (order.getWorkerId() != null || !"SUBMITTED".equals(order.getStatus())) {
            throw AuthException.badRequest("工单当前状态不可手工派单: status=" + order.getStatus(),
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        LocalDateTime appointmentTime = order.getAppointmentTime();
        Slot slot = toSlot(appointmentTime);
        if (slot == null) {
            throw AuthException.badRequest("工单缺少有效预约时间，无法派单",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }

        List<ManualCandidate> result = new ArrayList<>();
        for (User worker : userRepository.findByRoleAndIsDeleted("WORKER", 0)) {
            if (!"ACTIVE".equalsIgnoreCase(worker.getStatus())) {
                continue;
            }
            WorkerSchedule schedule = workerScheduleRepository
                    .findByWorkerIdAndWorkDateAndTimeSlot(worker.getId(), slot.date(), slot.name())
                    .orElse(null);
            boolean specialtyMatch = hasSpecialty(worker.getId(), order.getCategoryId());
            boolean available = true;
            String reason;
            if (schedule == null) {
                available = false;
                reason = "目标时段无排班";
            } else if (!"FREE".equals(schedule.getStatus())) {
                available = false;
                reason = "该时段状态为" + schedule.getStatus();
            } else if (schedule.getCurOrders() >= schedule.getMaxOrders()) {
                available = false;
                reason = "该时段已饱和";
            } else {
                List<RepairOrder> conflicts = repairOrderRepository.findWorkerConflictsExcludingOrder(
                        worker.getId(), appointmentTime.minusHours(1), appointmentTime.plusHours(1),
                        CLOSED_STATUSES, orderId);
                if (!conflicts.isEmpty()) {
                    available = false;
                    reason = "目标时段前后 1 小时已有活单";
                } else if (!specialtyMatch) {
                    reason = "专长不匹配（可强制指派）";
                } else {
                    reason = "可派单";
                }
            }
            result.add(new ManualCandidate(worker.getId(), worker.getRealName(), specialtyMatch,
                    available, reason,
                    schedule == null ? null : schedule.getCurOrders(),
                    schedule == null ? null : schedule.getMaxOrders(),
                    schedule == null ? null : schedule.getArea()));
        }
        result.sort(Comparator.comparingInt((ManualCandidate c) -> c.available() ? 0 : 1)
                .thenComparingInt(c -> c.specialtyMatch() ? 0 : 1)
                .thenComparingInt(c -> c.curOrders() == null ? 999 : c.curOrders())
                .thenComparingLong(ManualCandidate::workerId));
        return result;
    }

    @Override
    @Transactional
    public RepairOrder reschedule(Long orderId, LocalDateTime newTime) {
        if (newTime == null || newTime.isBefore(LocalDateTime.now())) {
            throw AuthException.badRequest("改约时间必须晚于当前时间",
                    ErrorCode.VALIDATION_ERROR, "ORDER");
        }
        RepairOrder order = repairOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AuthException.badRequest("工单不存在: " + orderId));
        if (Boolean.TRUE.equals(order.getIsDeleted())) {
            throw AuthException.badRequest("工单不存在或已删除");
        }
        requireRescheduleAccess(order);

        String oldStatus = order.getStatus();
        if (CLOSED_STATUSES.contains(oldStatus)) {
            throw AuthException.badRequest("工单已" + oldStatus + "，不可改约",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }
        if (!RESCHEDULABLE_STATUSES.contains(oldStatus)) {
            throw AuthException.badRequest("工单当前状态为" + oldStatus
                            + "，仅待派单/已派单/已改约可改约",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER");
        }

        Slot oldSlot = toSlot(order.getAppointmentTime());
        Slot newSlot = toSlot(newTime);
        Long workerId = order.getWorkerId();

        if (workerId != null) {
            // 排除当前工单自身：改约前后落在同一 ±1 小时窗口时不能把自己判成冲突
            List<RepairOrder> conflicts = repairOrderRepository.findWorkerConflictsExcludingOrder(
                    workerId, newTime.minusHours(1), newTime.plusHours(1),
                    CLOSED_STATUSES, orderId);
            if (!conflicts.isEmpty()) {
                throw AuthException.badRequest("改约冲突：该师傅在目标时段前后 1 小时内已有 "
                                + conflicts.size() + " 张活单（最近：" + conflicts.get(0).getOrderNo()
                                + "），请改约其他时间",
                        ErrorCode.ORDER_STATE_INVALID, "ORDER");
            }

            boolean sameSlot = oldSlot != null && oldSlot.equals(newSlot);
            if (!sameSlot) {
                WorkerSchedule target = workerScheduleRepository
                        .findByWorkerIdAndWorkDateAndTimeSlot(workerId, newSlot.date(), newSlot.name())
                        .orElseThrow(() -> AuthException.badRequest("师傅在目标时段无排班，无法改约",
                                ErrorCode.ORDER_STATE_INVALID, "ORDER"));
                if (!"FREE".equals(target.getStatus())) {
                    throw AuthException.badRequest("师傅目标时段状态为" + target.getStatus() + "，不可改约",
                            ErrorCode.ORDER_STATE_INVALID, "ORDER");
                }
                if (target.getCurOrders() >= target.getMaxOrders()) {
                    throw AuthException.badRequest("师傅目标时段已饱和，无法改约",
                            ErrorCode.ORDER_STATE_INVALID, "ORDER");
                }
                // 迁移排班负载：旧时段 -1，新时段 +1；两步在同一个事务里，失败整体回滚。
                if (oldSlot != null) {
                    workerScheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(
                                    workerId, oldSlot.date(), oldSlot.name())
                            .ifPresent(s -> workerScheduleRepository.decrementCurOrders(s.getId()));
                }
                if (workerScheduleRepository.incrementCurOrders(target.getId()) == 0) {
                    throw AuthException.badRequest("师傅目标时段已被并发占满，请改约其他时间",
                            ErrorCode.ORDER_STATE_INVALID, "ORDER");
                }
            }
        }

        LocalDateTime now = LocalDateTime.now();
        order.setAppointmentTime(newTime);
        order.setGmtModified(now);
        // 改约也是一次写操作，推进版本号，避免前端拿着旧 version 继续做状态流转。
        order.setVersion((order.getVersion() == null ? 0 : order.getVersion()) + 1);
        boolean keepWorker = workerId != null;
        String finalStatus = keepWorker ? "ASSIGNED" : "SUBMITTED";
        order.setStatus(finalStatus);
        repairOrderRepository.save(order);

        String requestKey = "rs:" + orderId + ":"
                + Integer.toHexString(newTime.toString().hashCode());
        orderProgressService.recordReschedule(orderId, oldStatus, finalStatus,
                "改约至 " + newTime.toString().replace('T', ' '), requestKey);

        if (!keepWorker) {
            // 待派单工单改约后重新进入自动派单，派不出去就留在 SUBMITTED，管理员可手工兜底。
            try {
                Assignment reassigned = autoAssign(orderId);
                log.info("[改约] 工单#{} 已改约并重新派单给师傅#{}", orderId, reassigned.getWorkerId());
            } catch (Exception e) {
                log.warn("[改约] 工单#{} 已改约并回到待派池，自动重派失败：{}", orderId, e.getMessage());
            }
        }
        return repairOrderRepository.findById(orderId).orElse(order);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Assignment> findAssignments(Long orderId) {
        return assignmentRepository.findByOrderIdOrderByGmtCreateDesc(orderId);
    }

    // ------------------------------------------------------------------
    // 评分与候选集
    // ------------------------------------------------------------------

    /** 候选师傅：排除超时原师傅 → 专长匹配 → 排班可用 → 冲突校验 → 评分排序 */
    private List<Candidate> collectCandidates(RepairOrder order, Long excludedWorkerId,
                                               DispatchWeights weights) {
        Slot slot = toSlot(order.getAppointmentTime());
        if (slot == null) {
            throw new IllegalArgumentException("工单缺少有效预约时间，无法自动派单");
        }
        List<Long> skilled = workerSpecialtyRepository.findWorkerIdByCategoryId(order.getCategoryId());
        List<Candidate> candidates = new ArrayList<>();
        for (WorkerSchedule ws : workerScheduleRepository.findByWorkDate(slot.date())) {
            if (excludedWorkerId != null && excludedWorkerId.equals(ws.getWorkerId())) {
                continue; // 超时改派：不再派回给同一个没接单的师傅
            }
            if (!slot.name().equals(ws.getTimeSlot()) || skilled.contains(ws.getWorkerId()) == false) {
                continue;
            }
            if (!"FREE".equals(ws.getStatus()) || ws.getCurOrders() >= ws.getMaxOrders()) {
                continue; // 冲突：休息/繁忙/已饱和
            }
            // 冲突：该师傅在预约时刻 ±1 小时窗口内已有活单
            List<RepairOrder> conflicts = repairOrderRepository.findWorkerConflicts(
                    ws.getWorkerId(), order.getAppointmentTime().minusHours(1),
                    order.getAppointmentTime().plusHours(1), CLOSED_STATUSES);
            if (!conflicts.isEmpty()) {
                continue;
            }
            candidates.add(score(order, ws, weights));
        }
        candidates.sort((a, b) -> b.score.compareTo(a.score));
        return candidates;
    }

    /**
     * 评分模型（满分 100）：四项分值来自 system_config，默认 40/30/20/10。
     * 专长匹配（候选集内必有）+ 负载均衡（剩余容量比例）
     * + 区域就近（排班区域覆盖工单楼栋）+ 紧急加权（HIGH 全额，MEDIUM 半额）。
     */
    private Candidate score(RepairOrder order, WorkerSchedule ws, DispatchWeights weights) {
        BigDecimal score = BigDecimal.ZERO;
        List<String> reasons = new ArrayList<>();

        int specialtyScore = weights.specialtyPoints();
        score = score.add(BigDecimal.valueOf(specialtyScore));
        reasons.add("专长匹配+" + specialtyScore);

        double freeRatio = (ws.getMaxOrders() - ws.getCurOrders()) / (double) Math.max(ws.getMaxOrders(), 1);
        int loadScore = (int) Math.round(freeRatio * weights.loadPoints());
        score = score.add(BigDecimal.valueOf(loadScore));
        reasons.add("负载均衡+" + loadScore);

        int distancePoints = weights.distancePoints();
        int distanceScore;
        if (ws.getArea() == null || ws.getArea().isBlank()) {
            distanceScore = (int) Math.round(distancePoints * 0.75); // 全区师傅次优
        } else if (ws.getArea().contains(order.getBuilding())) {
            distanceScore = distancePoints; // 排班区域直接覆盖工单楼栋最优
        } else {
            distanceScore = (int) Math.round(distancePoints * 0.5);
        }
        score = score.add(BigDecimal.valueOf(distanceScore));
        reasons.add("区域就近+" + distanceScore);

        int emergencyScore = "HIGH".equals(order.getEmergencyLevel()) ? weights.urgencyPoints()
                : "MEDIUM".equals(order.getEmergencyLevel()) ? (int) Math.round(weights.urgencyPoints() / 2.0) : 0;
        if (emergencyScore > 0) {
            // 紧急工单偏向负载更低的师傅，尽快消化
            emergencyScore = (int) Math.round(emergencyScore * freeRatio);
            score = score.add(BigDecimal.valueOf(emergencyScore));
            reasons.add("紧急加权+" + emergencyScore);
        }

        return new Candidate(ws.getWorkerId(), ws.getId(), score.setScale(2, RoundingMode.HALF_UP),
                "调度Agent: " + String.join(", ", reasons) + "（排班#" + ws.getId() + " " + ws.getWorkDate() + " " + ws.getTimeSlot() + "）");
    }

    private Assignment buildRecord(Long orderId, Candidate c, boolean success) {
        Assignment a = new Assignment();
        a.setOrderId(orderId);
        a.setWorkerId(c.workerId);
        a.setAssignScore(c.score);
        a.setAssignReason(c.reason);
        a.setIsSuccess(success);
        LocalDateTime now = LocalDateTime.now();
        a.setGmtCreate(now);
        a.setGmtModified(now);
        return a;
    }

    /** 师傅专长是否覆盖工单类别；类别为空时不做限制 */
    private boolean hasSpecialty(Long workerId, Long categoryId) {
        if (categoryId == null) {
            return true;
        }
        return workerSpecialtyRepository.findByWorkerId(workerId).stream()
                .anyMatch(item -> categoryId.equals(item.getCategoryId()));
    }

    /**
     * 改约权限：管理员可改任意工单；学生只能改自己的工单；师傅只能改自己名下的工单。
     * 接口层只校验 dispatch:reschedule，具体数据范围必须在这里兜住，避免越权改别人的工单。
     */
    private void requireRescheduleAccess(RepairOrder order) {
        Long userId = AuthContext.userId();
        if (userId == null) {
            throw AuthException.unauthorized("未登录或会话已失效");
        }
        Set<String> roles = AuthContext.roles();
        if (roles.contains("ADMIN")) {
            return;
        }
        if (roles.contains("STUDENT") && userId.equals(order.getStudentId())) {
            return;
        }
        if (roles.contains("WORKER") && userId.equals(order.getWorkerId())) {
            return;
        }
        throw AuthException.forbidden("无权改约该工单",
                ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    /** 预约时间 → 排班日期 + 时段 */
    private Slot toSlot(LocalDateTime time) {
        if (time == null) {
            return null;
        }
        LocalTime t = time.toLocalTime();
        String name = t.isBefore(LocalTime.NOON) ? "MORNING"
                : t.isBefore(LocalTime.of(18, 0)) ? "AFTERNOON" : "EVENING";
        return new Slot(time.toLocalDate(), name);
    }

    private record Slot(LocalDate date, String name) {
    }

    private record Candidate(Long workerId, Long scheduleId, BigDecimal score, String reason) {
    }
}
