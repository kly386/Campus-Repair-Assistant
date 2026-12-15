package com.example.campusrepair.ai;

import com.example.campusrepair.enums.OrderStatus;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AI 测试：工单状态机枚举的流转白名单与终态判断。 */
class OrderStatusAiTest {

    @Test
    void submittedShouldOnlyAllowAssignedOrCancelled() {
        assertEquals(Set.of(OrderStatus.ASSIGNED, OrderStatus.CANCELLED),
                OrderStatus.SUBMITTED.allowedTargets());
        assertTrue(OrderStatus.SUBMITTED.canTransitionTo(OrderStatus.ASSIGNED));
        assertFalse(OrderStatus.SUBMITTED.canTransitionTo(OrderStatus.COMPLETED));
    }

    @Test
    void pendingAcceptShouldAllowCompletedOrReworkToProcessing() {
        assertTrue(OrderStatus.PENDING_ACCEPT.canTransitionTo(OrderStatus.COMPLETED));
        assertTrue(OrderStatus.PENDING_ACCEPT.canTransitionTo(OrderStatus.PROCESSING));
        assertFalse(OrderStatus.PENDING_ACCEPT.canTransitionTo(OrderStatus.CANCELLED));
    }

    @Test
    void completedAndCancelledShouldBeTerminal() {
        assertTrue(OrderStatus.COMPLETED.isTerminal());
        assertTrue(OrderStatus.CANCELLED.isTerminal());
        assertFalse(OrderStatus.PROCESSING.isTerminal());
        assertFalse(OrderStatus.COMPLETED.canTransitionTo(OrderStatus.PROCESSING));
    }

    @Test
    void fromCodeShouldTrimAndIgnoreCaseAndRejectUnknown() {
        assertEquals(OrderStatus.ASSIGNED, OrderStatus.fromCode(" assigned "));
        assertThrows(IllegalArgumentException.class, () -> OrderStatus.fromCode("UNKNOWN"));
        assertThrows(IllegalArgumentException.class, () -> OrderStatus.fromCode(null));
    }
}
