package com.example.campusrepair.ai;

import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.repository.TrackEventRepository;
import com.example.campusrepair.repository.UserProfileRepository;
import com.example.campusrepair.service.impl.TrackServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：埋点上报过滤、实时画像特征累加与异常降级。 */
@ExtendWith(MockitoExtension.class)
class TrackServiceImplAiTest {

    @Mock
    private TrackEventRepository trackEventRepository;
    @Mock
    private UserProfileRepository userProfileRepository;
    @Mock
    private StreamEventPublisher streamEventPublisher;

    @Test
    void reportShouldAccumulateClickFeatureAndPublishKafkaEvent() {
        when(trackEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TrackEventRequest request = new TrackEventRequest();
        request.setEventId("e-1");
        request.setEventType("click");
        request.setTargetType("order");
        request.setTargetId(5L);
        request.setPage("/orders");
        request.setSessionId("s-1");

        TrackServiceImpl service = service();
        service.report(9L, request);

        UserProfileView view = service.profile(9L);
        assertEquals(1L, view.getEventTotal());
        assertEquals(1L, view.getClickCnt());
        assertTrue(view.isRealtime());
        verify(streamEventPublisher).publishTrack(eq(9L), eq("e-1"), eq("click"), eq("order"),
                eq(5L), eq("/orders"), eq(0), eq("s-1"));
    }

    @Test
    void reportShouldIgnoreUnknownEventTypeAndNullInput() {
        TrackEventRequest invalid = new TrackEventRequest();
        invalid.setEventType("hack");
        service().report(9L, invalid);
        service().report(null, invalid);
        service().report(9L, null);

        verify(trackEventRepository, never()).save(any());
        verify(streamEventPublisher, never()).publishTrack(any(), anyString(), anyString(),
                any(), any(), any(), any(), any());
    }

    @Test
    void profileShouldFallbackToEmptyViewWhenSnapshotMissing() {
        when(userProfileRepository.findByUserId(9L)).thenReturn(Optional.empty());

        UserProfileView view = service().profile(9L);

        assertNotNull(view);
        assertEquals(0L, view.getEventTotal());
        assertEquals("低活跃", view.getActiveLevel());
    }

    @Test
    void recentEventsShouldReturnEmptyListWhenRepositoryFails() {
        when(trackEventRepository.findTop20ByUserIdOrderByIdDesc(9L))
                .thenThrow(new IllegalStateException("db down"));

        assertEquals(List.of(), service().recentEvents(9L));
    }

    private TrackServiceImpl service() {
        return new TrackServiceImpl(trackEventRepository, userProfileRepository, streamEventPublisher);
    }
}
