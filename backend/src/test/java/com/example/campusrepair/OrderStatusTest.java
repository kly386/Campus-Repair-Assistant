package com.example.campusrepair;

import com.example.campusrepair.enums.OrderStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderStatusTest {

    @Test
    void shouldAllowMainProgressChain() {
        assertTrue(OrderStatus.SUBMITTED.canTransitionTo(OrderStatus.ASSIGNED));
        assertTrue(OrderStatus.ASSIGNED.canTransitionTo(OrderStatus.ON_THE_WAY));
        assertTrue(OrderStatus.ON_THE_WAY.canTransitionTo(OrderStatus.PROCESSING));
        assertTrue(OrderStatus.PROCESSING.canTransitionTo(OrderStatus.PENDING_ACCEPT));
        assertTrue(OrderStatus.PENDING_ACCEPT.canTransitionTo(OrderStatus.COMPLETED));
    }

    @Test
    void shouldSupportAcceptanceRejection() {
        assertTrue(OrderStatus.PENDING_ACCEPT.canTransitionTo(OrderStatus.PROCESSING));
    }

    @Test
    void shouldRejectIllegalTransitions() {
        assertFalse(OrderStatus.COMPLETED.canTransitionTo(OrderStatus.PROCESSING));
        assertFalse(OrderStatus.CANCELLED.canTransitionTo(OrderStatus.ASSIGNED));
        assertFalse(OrderStatus.SUBMITTED.canTransitionTo(OrderStatus.PROCESSING));
    }

    @Test
    void shouldSupportRescheduleRecovery() {
        assertTrue(OrderStatus.ASSIGNED.canTransitionTo(OrderStatus.RESCHEDULED));
        assertTrue(OrderStatus.RESCHEDULED.canTransitionTo(OrderStatus.ASSIGNED));
        assertTrue(OrderStatus.RESCHEDULED.canTransitionTo(OrderStatus.SUBMITTED));
    }
}