package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.datasource.Slave;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.mq.OrderMessage;
import com.example.campusrepair.mq.OrderMessageQueue;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.service.AiParseLogService;
import com.example.campusrepair.service.RepairOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * 报修工单服务实现
 *
 * @Description 报修工单业务逻辑实现：状态/时间初始化、工单号与幂等键生成、
 *              紧急度规范化、报修人取当前登录用户
 * @Author 开璐瑶
 * @Date 2026-09-22
 * @Version 1.0
 */
@Service
public class RepairOrderServiceImpl implements RepairOrderService {

    /** 合法紧急度集合（与 repair_order.emergency_level 注释约定一致） */
    private static final Set<String> EMERGENCY_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");

    private static final Random ORDER_RANDOM = new Random();

    private final RepairOrderRepository repairOrderRepository;
    private final OrderMessageQueue orderMessageQueue;
    private final StreamEventPublisher streamEventPublisher;
    private final AiParseLogService parseLogService;

    @Autowired
    public RepairOrderServiceImpl(RepairOrderRepository repairOrderRepository,
                                  OrderMessageQueue orderMessageQueue,
                                  StreamEventPublisher streamEventPublisher,
                                  AiParseLogService parseLogService) {
        this.repairOrderRepository = repairOrderRepository;
        this.orderMessageQueue = orderMessageQueue;
        this.streamEventPublisher = streamEventPublisher;
        this.parseLogService = parseLogService;
    }

    public RepairOrderServiceImpl(RepairOrderRepository repairOrderRepository,
                                  OrderMessageQueue orderMessageQueue,
                                  StreamEventPublisher streamEventPublisher) {
        this(repairOrderRepository, orderMessageQueue, streamEventPublisher, null);
    }

    @Override
    public RepairOrder createOrder(RepairOrder order) {
        // 1) 构造“白名单对象”，避免前端伪造状态/维修员/评分等敏感字段
        LocalDateTime now = LocalDateTime.now();
        RepairOrder safe = new RepairOrder();
        safe.setGmtCreate(now);
        safe.setGmtModified(now);
        safe.setStatus("SUBMITTED");

        // 强制归属当前登录用户（防止伪造 studentId）
        Long currentUserId = AuthContext.userId();
        boolean isAdmin = AuthContext.roles().contains("ADMIN");
        if (isAdmin && order.getStudentId() != null) {
            safe.setStudentId(order.getStudentId());
        } else {
            safe.setStudentId(currentUserId);
        }

        // 仅允许白名单字段
        safe.setTitle(order.getTitle());
        safe.setDescription(order.getDescription());
        safe.setBuilding(order.getBuilding());
        safe.setRoom(order.getRoom());
        safe.setCategoryId(order.getCategoryId());
        safe.setContactPhone(order.getContactPhone());
        safe.setBackupPhone(order.getBackupPhone());
        safe.setAppointmentTime(order.getAppointmentTime());
        safe.setAiParsedInfo(order.getAiParsedInfo());
        safe.setAiConfidence(order.getAiConfidence());

        // 2) 生成订单号/幂等键/版本号：防重复提交并便于追踪
        if (!StringUtils.hasText(order.getOrderNo())) {
            safe.setOrderNo("RO" + now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                    + String.format("%03d", ORDER_RANDOM.nextInt(1000)));
        } else {
            safe.setOrderNo(order.getOrderNo());
        }
        // 幂等键
        if (!StringUtils.hasText(order.getIdempotencyKey())) {
            safe.setIdempotencyKey("auto-" + java.util.UUID.randomUUID());
        } else {
            safe.setIdempotencyKey(order.getIdempotencyKey());
        }
        // 优先级规范化
        safe.setEmergencyLevel(normalizeEmergency(order.getEmergencyLevel()));
        // 版本号
        safe.setVersion(0);

        // 3) 落库并回填AI解析日志（把草稿parse记录关联到正式工单）
        RepairOrder saved = repairOrderRepository.save(safe);
        if (parseLogService != null) {
            parseLogService.completeSubmit(saved.getId(), safe.getAiParsedInfo());
        }

        // 4) 旁路事件：派单消息/流事件失败不影响工单创建
        orderMessageQueue.send(new OrderMessage(OrderMessage.ORDER_SUBMITTED, saved.getId()));
        // 埋点/流事件（失败不影响）
        streamEventPublisher.publishSubmitted(saved);
        return saved;
    }

    private String normalizeEmergency(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "LOW";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return EMERGENCY_LEVELS.contains(upper) ? upper : "LOW";
    }

    @Override
    public RepairOrder updateOrder(RepairOrder order) {
        if (order == null || order.getId() == null) {
            throw new IllegalArgumentException("工单ID不能为空");
        }
        RepairOrder existing = repairOrderRepository.findById(order.getId()).orElse(null);
        if (existing == null) {
            throw new IllegalArgumentException("工单不存在");
        }
        boolean isAdmin = AuthContext.roles().contains("ADMIN");
        boolean isMaintainer = AuthContext.roles().contains("MAINTAINER");
        boolean isStudent = AuthContext.roles().contains("STUDENT");
        if (isStudent && !isAdmin && !AuthContext.userId().equals(existing.getStudentId())) {
            throw com.example.campusrepair.exception.AuthException.forbidden("无权修改他人工单",
                    com.example.campusrepair.exception.ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        // 白名单字段更新（防止批量赋值）
        if (StringUtils.hasText(order.getTitle())) existing.setTitle(order.getTitle());
        if (StringUtils.hasText(order.getDescription())) existing.setDescription(order.getDescription());
        if (StringUtils.hasText(order.getBuilding())) existing.setBuilding(order.getBuilding());
        if (StringUtils.hasText(order.getRoom())) existing.setRoom(order.getRoom());
        if (order.getCategoryId() != null) existing.setCategoryId(order.getCategoryId());
        if (order.getContactPhone() != null) existing.setContactPhone(order.getContactPhone());
        if (order.getBackupPhone() != null) existing.setBackupPhone(order.getBackupPhone());
        if (order.getAppointmentTime() != null) existing.setAppointmentTime(order.getAppointmentTime());
        if (order.getEmergencyLevel() != null) existing.setEmergencyLevel(normalizeEmergency(order.getEmergencyLevel()));
        // 仅更新允许的字段
        if (isAdmin || isMaintainer) {
            if (order.getWorkerId() != null) existing.setWorkerId(order.getWorkerId());
            // status changes should go through transition API; keep updateOrder from changing status
        }
        // 禁止通过通用更新接口修改：studentId/status/rating/feedback/confirmTime/finishTime/orderNo/idempotencyKey/version
        existing.setGmtModified(LocalDateTime.now());
        return repairOrderRepository.save(existing);
    }

    @Override
    public RepairOrder findById(Long id) {
        return repairOrderRepository.findById(id).orElse(null);
    }

    @Override
    public List<RepairOrder> findByStudentId(Long studentId) {
        return repairOrderRepository.findByStudentId(studentId);
    }

    @Override
    @Slave
    public List<RepairOrder> findByStatus(String status) {
        return repairOrderRepository.findByStatus(status);
    }

    @Override
    public void deleteById(Long id) {
        repairOrderRepository.deleteById(id);
    }
}