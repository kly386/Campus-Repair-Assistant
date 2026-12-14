package com.example.campusrepair.ai;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.mq.OrderMessage;
import com.example.campusrepair.mq.OrderMessageQueue;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.impl.RepairOrderServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：工单创建初始化、默认值、派单消息投递与修改权限。 */
@ExtendWith(MockitoExtension.class)
class RepairOrderServiceImplAiTest {

    @Mock
    private RepairOrderRepository repairOrderRepository;
    @Mock
    private OrderMessageQueue orderMessageQueue;
    @Mock
    private StreamEventPublisher streamEventPublisher;

    @AfterEach
    void clearAuth() {
        AuthContext.clear();
    }

    @Test
    void createOrderShouldInitializeDefaultsAndPublishSubmittedEvent() {
        login(9L, "STUDENT");
        RepairOrder input = new RepairOrder();
        input.setTitle("空调不制冷");
        input.setDescription("开启后不制冷");
        input.setBuilding("1号楼");
        input.setRoom("101");
        input.setEmergencyLevel("high");
        input.setContactPhone("13800000000");
        when(repairOrderRepository.save(any(RepairOrder.class))).thenAnswer(invocation -> {
            RepairOrder order = invocation.getArgument(0);
            order.setId(50L);
            return order;
        });

        RepairOrder saved = service().createOrder(input);

        assertEquals(50L, saved.getId());
        assertEquals("SUBMITTED", saved.getStatus());
        assertEquals(9L, saved.getStudentId());
        assertEquals("HIGH", saved.getEmergencyLevel());
        assertNotNull(saved.getOrderNo());
        assertTrue(saved.getIdempotencyKey().startsWith("auto-"));
        ArgumentCaptor<OrderMessage> captor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderMessageQueue).send(captor.capture());
        assertEquals(OrderMessage.ORDER_SUBMITTED, captor.getValue().type());
        assertEquals(50L, captor.getValue().orderId());
        verify(streamEventPublisher).publishSubmitted(saved);
    }

    @Test
    void createOrderShouldKeepProvidedOrderNoAndIdempotencyKeyAndFallbackInvalidEmergency() {
        login(9L, "STUDENT");
        RepairOrder input = new RepairOrder();
        input.setTitle("台灯不亮");
        input.setDescription("不亮");
        input.setOrderNo("RO-CUSTOM-1");
        input.setIdempotencyKey("idem-1");
        input.setEmergencyLevel("URGENT");
        when(repairOrderRepository.save(any(RepairOrder.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        RepairOrder saved = service().createOrder(input);

        assertEquals("RO-CUSTOM-1", saved.getOrderNo());
        assertEquals("idem-1", saved.getIdempotencyKey());
        assertEquals("LOW", saved.getEmergencyLevel());
    }

    @Test
    void updateOrderShouldRejectStudentEditingOthersOrder() {
        login(7L, "STUDENT");
        RepairOrder existing = new RepairOrder();
        existing.setId(8L);
        existing.setStudentId(9L);
        when(repairOrderRepository.findById(8L)).thenReturn(Optional.of(existing));
        RepairOrder request = new RepairOrder();
        request.setId(8L);

        assertThrows(AuthException.class, () -> service().updateOrder(request));
    }

    @Test
    void updateOrderShouldRejectMissingOrderOrMissingId() {
        assertThrows(IllegalArgumentException.class, () -> service().updateOrder(new RepairOrder()));
        RepairOrder request = new RepairOrder();
        request.setId(99L);
        when(repairOrderRepository.findById(99L)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service().updateOrder(request));
    }

    private RepairOrderServiceImpl service() {
        return new RepairOrderServiceImpl(repairOrderRepository, orderMessageQueue, streamEventPublisher);
    }

    private void login(Long userId, String role) {
        AuthContext.set(new LoginPrincipal(userId, role.toLowerCase(), "sid-ai",
                Set.of(role), Set.of("*:*")));
    }
}
