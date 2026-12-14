package com.example.campusrepair.ai;

import com.example.campusrepair.controller.EvaluationController;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.service.EvaluationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：评价接口层参数委托与响应封装。 */
@ExtendWith(MockitoExtension.class)
class EvaluationControllerAiTest {

    @Mock
    private EvaluationService evaluationService;

    @Test
    void submitShouldDelegateAndReturnSubmittedMessage() {
        EvaluationRequest request = new EvaluationRequest();
        request.setOrderId(10L);
        request.setScore(5);
        OrderEvaluation evaluation = new OrderEvaluation();
        when(evaluationService.submit(request)).thenReturn(evaluation);

        ApiResponse<OrderEvaluation> response =
                new EvaluationController(evaluationService).submit(request);

        assertEquals(200, response.getCode());
        assertEquals("评价已提交", response.getMessage());
        assertSame(evaluation, response.getData());
    }

    @Test
    void findByOrderShouldDelegate() {
        when(evaluationService.findByOrder(11L)).thenReturn(null);

        ApiResponse<OrderEvaluation> response =
                new EvaluationController(evaluationService).findByOrder(11L);

        assertEquals(200, response.getCode());
        verify(evaluationService).findByOrder(11L);
    }

    @Test
    void myEvaluationsShouldDelegate() {
        OrderEvaluation evaluation = new OrderEvaluation();
        when(evaluationService.myEvaluations()).thenReturn(List.of(evaluation));

        ApiResponse<List<OrderEvaluation>> response =
                new EvaluationController(evaluationService).myEvaluations();

        assertEquals(1, response.getData().size());
    }

    @Test
    void pendingOrdersShouldDelegate() {
        RepairOrder order = new RepairOrder();
        order.setId(20L);
        when(evaluationService.pendingOrders()).thenReturn(List.of(order));

        ApiResponse<List<RepairOrder>> response =
                new EvaluationController(evaluationService).pendingOrders();

        assertEquals(20L, response.getData().get(0).getId());
    }

    @Test
    void myKnowledgeCandidatesShouldDelegate() {
        KnowledgeBase candidate = new KnowledgeBase();
        candidate.setReviewStatus("PENDING");
        when(evaluationService.myKnowledgeCandidates()).thenReturn(List.of(candidate));

        ApiResponse<List<KnowledgeBase>> response =
                new EvaluationController(evaluationService).myKnowledgeCandidates();

        assertEquals("PENDING", response.getData().get(0).getReviewStatus());
    }
}
