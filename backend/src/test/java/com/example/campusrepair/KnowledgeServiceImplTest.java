package com.example.campusrepair;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeHistory;
import com.example.campusrepair.entity.KnowledgeStep;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeHistoryRepository;
import com.example.campusrepair.repository.KnowledgeStepRepository;
import com.example.campusrepair.service.impl.KnowledgeServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeServiceImplTest {

    @Mock
    private KnowledgeBaseRepository knowledgeRepository;
    @Mock
    private KnowledgeHistoryRepository historyRepository;
    @Mock
    private KnowledgeStepRepository stepRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    @Test
    void rollbackLegacyHistoryPreservesCurrentStructuredFieldsAndSteps() {
        KnowledgeHistory history = new KnowledgeHistory();
        history.setId(42L);
        history.setKnowledgeId(7L);
        history.setTitle("历史标题");
        history.setQuestion("历史问题");
        history.setAnswer("历史答案");
        history.setReviewStatus("APPROVED");

        KnowledgeBase current = new KnowledgeBase();
        current.setId(7L);
        current.setTitle("当前标题");
        current.setQuestion("当前问题");
        current.setAnswer("当前答案");
        current.setReviewStatus("APPROVED");
        current.setSafetyLevel("HIGH");
        current.setReportCondition("发现异常立即报修");
        current.setEquipmentType("电热水器");
        current.setContentVersion(5);

        KnowledgeStep currentStep = new KnowledgeStep();
        currentStep.setKnowledgeId(7L);
        currentStep.setStepOrder(1);
        currentStep.setInstruction("观察指示灯");
        currentStep.setRequiresProfessional(true);

        when(historyRepository.findById(42L)).thenReturn(Optional.of(history));
        when(knowledgeRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(current));
        when(stepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of(currentStep));
        when(knowledgeRepository.save(any(KnowledgeBase.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service().rollback(42L);

        assertEquals("历史标题", current.getTitle());
        assertEquals("电热水器", current.getEquipmentType());
        assertEquals("HIGH", current.getSafetyLevel());
        assertEquals("发现异常立即报修", current.getReportCondition());
        assertEquals(6, current.getContentVersion());
        verify(stepRepository, never()).deleteByKnowledgeId(7L);
    }

    @Test
    void rollbackV2HistoryRestoresStructuredFieldsAndSteps() {
        KnowledgeHistory history = new KnowledgeHistory();
        history.setId(43L);
        history.setKnowledgeId(7L);
        history.setTitle("V2历史标题");
        history.setQuestion("V2历史问题");
        history.setAnswer("V2历史答案");
        history.setReviewStatus("APPROVED");
        history.setKeyword("heater,noise");
        history.setCategoryId(null);
        history.setEquipmentType("电热水器");
        history.setFaultType("异响");
        history.setSafetyLevel("HIGH");
        history.setReportCondition("出现漏电立即报修");
        history.setStepsJson("[{\"stepOrder\":1,\"instruction\":\"观察指示灯\",\"riskLevel\":\"LOW\",\"requiresProfessional\":true}]");

        KnowledgeBase current = new KnowledgeBase();
        current.setId(7L);
        current.setTitle("当前标题");
        current.setQuestion("当前问题");
        current.setAnswer("当前答案");
        current.setReviewStatus("PENDING");
        current.setKeyword("current");
        current.setCategoryId(12L);
        current.setEquipmentType("空调");
        current.setSafetyLevel("LOW");
        current.setContentVersion(5);

        when(historyRepository.findById(43L)).thenReturn(Optional.of(history));
        when(knowledgeRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(current));
        when(stepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of());
        when(knowledgeRepository.save(any(KnowledgeBase.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service().rollback(43L);

        assertEquals("V2历史标题", current.getTitle());
        assertEquals("heater,noise", current.getKeyword());
        assertNull(current.getCategoryId());
        assertEquals("电热水器", current.getEquipmentType());
        assertEquals("异响", current.getFaultType());
        assertEquals("HIGH", current.getSafetyLevel());
        assertEquals("出现漏电立即报修", current.getReportCondition());
        verify(stepRepository).deleteByKnowledgeId(7L);
        verify(stepRepository).saveAll(any());
    }

    @Test
    void rollbackRejectsApprovedHighRiskHistoryWithStudentStep() {
        KnowledgeHistory history = new KnowledgeHistory();
        history.setId(44L);
        history.setKnowledgeId(7L);
        history.setTitle("高风险历史");
        history.setQuestion("高风险问题");
        history.setAnswer("高风险答案");
        history.setReviewStatus("APPROVED");
        history.setKeyword("high-risk");
        history.setSafetyLevel("HIGH");
        history.setReportCondition("有异常立即报修");
        history.setStepsJson("[{\"stepOrder\":1,\"instruction\":\"拆开设备外壳\",\"riskLevel\":\"HIGH\",\"requiresProfessional\":false}]");

        KnowledgeBase current = new KnowledgeBase();
        current.setId(7L);

        when(historyRepository.findById(44L)).thenReturn(Optional.of(history));
        when(knowledgeRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(current));

        assertThrows(ResponseStatusException.class, () -> service().rollback(44L));

        verify(historyRepository, never()).save(any(KnowledgeHistory.class));
        verify(knowledgeRepository, never()).save(any(KnowledgeBase.class));
        verify(stepRepository, never()).deleteByKnowledgeId(7L);
    }

    private KnowledgeServiceImpl service() {
        return new KnowledgeServiceImpl(
                knowledgeRepository,
                historyRepository,
                null,
                stepRepository,
                null,
                eventPublisher,
                new ObjectMapper(),
                null,
                null,
                null);
    }
}
