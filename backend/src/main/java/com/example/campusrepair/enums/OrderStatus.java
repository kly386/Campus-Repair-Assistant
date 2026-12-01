package com.example.campusrepair.enums;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 工单状态及合法流转规则。
 *
 * <p>状态机是进度跟踪的唯一合法性依据，任何状态变更必须先经过本枚举校验。</p>
 */
public enum OrderStatus {

    SUBMITTED("待派单"),
    ASSIGNED("已派单"),
    ON_THE_WAY("上门中"),
    PROCESSING("处理中"),
    PENDING_ACCEPT("待验收"),
    COMPLETED("已完成"),
    CANCELLED("已取消"),
    RESCHEDULED("已改约");

    private static final Map<OrderStatus, Set<OrderStatus>> TRANSITIONS;

    static {
        Map<OrderStatus, Set<OrderStatus>> transitions = new EnumMap<>(OrderStatus.class);
        transitions.put(SUBMITTED, Collections.unmodifiableSet(EnumSet.of(ASSIGNED, CANCELLED)));
        transitions.put(ASSIGNED, Collections.unmodifiableSet(EnumSet.of(ON_THE_WAY, CANCELLED, RESCHEDULED)));
        transitions.put(ON_THE_WAY, Collections.unmodifiableSet(EnumSet.of(PROCESSING, CANCELLED)));
        transitions.put(PROCESSING, Collections.unmodifiableSet(EnumSet.of(PENDING_ACCEPT, CANCELLED)));
        transitions.put(PENDING_ACCEPT, Collections.unmodifiableSet(EnumSet.of(COMPLETED, PROCESSING)));
        transitions.put(RESCHEDULED, Collections.unmodifiableSet(EnumSet.of(ASSIGNED, SUBMITTED, CANCELLED)));
        transitions.put(COMPLETED, Collections.emptySet());
        transitions.put(CANCELLED, Collections.emptySet());
        TRANSITIONS = Collections.unmodifiableMap(transitions);
    }

    private final String label;

    OrderStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public boolean canTransitionTo(OrderStatus target) {
        return TRANSITIONS.getOrDefault(this, Collections.emptySet()).contains(target);
    }

    public Set<OrderStatus> allowedTargets() {
        return TRANSITIONS.getOrDefault(this, Collections.emptySet());
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELLED;
    }

    public static OrderStatus fromCode(String code) {
        if (code == null) {
            throw new IllegalArgumentException("工单状态不能为空");
        }
        try {
            return OrderStatus.valueOf(code.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知工单状态: " + code);
        }
    }
}