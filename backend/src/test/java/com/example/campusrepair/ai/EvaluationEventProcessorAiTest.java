package com.example.campusrepair.ai;

import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.mq.EvaluationEventProcessor;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.NotificationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI 测试：评价事件 Kafka 消费处理器。
 * 覆盖幂等去重、通知生成、知识候选门槛、字段缺失异常。
 */
@ExtendWith(MockitoExtension.class)
class EvaluationEventProcessorAiTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private KnowledgeBaseRepository knowledgeBaseRepository;

    private EvaluationEventProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new EvaluationEventProcessor(jdbcTemplate, new ObjectMapper(),
                notificationRepository, knowledgeBaseRepository);
    }

    @Test
    void shouldCreateNotificationAndPendingKnowledgeCandidateWhenScoreHigh() throws Exception {
        when(jdbcTemplate.update(anyString(), anyString(), anyString())).thenReturn(1);
        when(knowledgeBaseRepository.existsBySourceOrderId(30L)).thenReturn(false);
        when(knowledgeBaseRepository.save(any(KnowledgeBase.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        boolean result = processor.process("campus-evaluation-event", """
                {"eventId":"EVALUATION_SUBMITTED:30","orderId":30,"orderNo":"RO-30",
                 "workerId":8,"score":5,"comment":"维修很及时","title":"空调不制冷",
                 "description":"空调开启后不制冷","result":"清洗滤网后恢复正常","categoryId":4}
                """);

        assertTrue(result);
        ArgumentCaptor<Notification> notificationCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(notificationCaptor.capture());
        assertEquals(8L, notificationCaptor.getValue().getUserId());
        assertEquals("EVALUATION", notificationCaptor.getValue().getType());
        assertTrue(notificationCaptor.getValue().getContent().contains("维修很及时"));

        ArgumentCaptor<KnowledgeBase> candidateCaptor = ArgumentCaptor.forClass(KnowledgeBase.class);
        verify(knowledgeBaseRepository).save(candidateCaptor.capture());
        KnowledgeBase candidate = candidateCaptor.getValue();
        assertEquals("ORDER", candidate.getSource());
        assertEquals(30L, candidate.getSourceOrderId());
        assertEquals("PENDING", candidate.getReviewStatus());
        assertEquals("PENDING", candidate.getIndexStatus());
        assertEquals("清洗滤网后恢复正常", candidate.getAnswer());
    }

    @Test
    void duplicateMessageShouldBeSkippedByIdempotentConsumeLog() throws Exception {
        when(jdbcTemplate.update(anyString(), anyString(), anyString())).thenReturn(0);

        boolean result = processor.process("campus-evaluation-event", """
                {"eventId":"EVALUATION_SUBMITTED:31","orderId":31,"workerId":8,"score":5,"result":"ok"}
                """);

        assertTrue(result);
        verify(notificationRepository, never()).save(any(Notification.class));
        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBase.class));
    }

    @Test
    void lowScoreShouldOnlyCreateNotificationNotKnowledgeCandidate() throws Exception {
        when(jdbcTemplate.update(anyString(), anyString(), anyString())).thenReturn(1);

        processor.process("campus-evaluation-event", """
                {"eventId":"EVALUATION_SUBMITTED:32","orderId":32,"workerId":8,"score":3,"result":"一般"}
                """);

        verify(notificationRepository).save(any(Notification.class));
        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBase.class));
    }

    @Test
    void existingOrderCandidateShouldNotBeCreatedTwice() throws Exception {
        when(jdbcTemplate.update(anyString(), anyString(), anyString())).thenReturn(1);
        when(knowledgeBaseRepository.existsBySourceOrderId(33L)).thenReturn(true);

        processor.process("campus-evaluation-event", """
                {"eventId":"EVALUATION_SUBMITTED:33","orderId":33,"score":5,"result":"修好了"}
                """);

        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBase.class));
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void missingOrderIdShouldThrowIllegalArgumentException() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> processor.process("campus-evaluation-event", "{\"score\":5}"));
        assertTrue(error.getMessage().contains("orderId"));
    }
}
