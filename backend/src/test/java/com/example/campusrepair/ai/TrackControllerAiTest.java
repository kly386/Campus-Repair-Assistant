package com.example.campusrepair.ai;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.controller.TrackController;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.InteractionGraphView;
import com.example.campusrepair.dto.RecommendationView;
import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.entity.TrackEvent;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.BehaviorAnalyticsService;
import com.example.campusrepair.service.TrackService;
import com.example.campusrepair.mq.BehaviorEventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：埋点上报与画像接口的容错、委托和字段映射。 */
@ExtendWith(MockitoExtension.class)
class TrackControllerAiTest {

    @Mock
    private TrackService trackService;
    @Mock
    private BehaviorAnalyticsService behaviorAnalyticsService;
    @Mock
    private BehaviorEventPublisher behaviorEventPublisher;

    @AfterEach
    void clearAuth() {
        AuthContext.clear();
    }

    @Test
    void trackShouldUseAuthContextUserIdAndIgnoreServiceFailure() {
        login(9L);
        TrackEventRequest request = new TrackEventRequest();
        request.setEventType("click");
        doThrow(new IllegalStateException("downstream error")).when(trackService).report(9L, request);

        ApiResponse<Void> response = controller().track(request);

        assertEquals(200, response.getCode());
        assertEquals("ok", response.getMessage());
        verify(trackService).report(9L, request);
    }

    @Test
    void meShouldDelegateToTrackProfile() {
        login(9L);
        UserProfileView view = new UserProfileView();
        view.setUserId(9L);
        when(trackService.profile(9L)).thenReturn(view);

        ApiResponse<UserProfileView> response = controller().me();

        assertEquals(9L, response.getData().getUserId());
    }

    @Test
    void myEventsShouldMapKnownFields() {
        login(9L);
        TrackEvent event = new TrackEvent();
        event.setId(1L);
        event.setEventType("stay");
        event.setTargetType("page");
        event.setTargetId(5L);
        event.setPage("/dashboard");
        event.setDurationMs(3000);
        event.setEventTime(LocalDateTime.of(2026, 12, 15, 10, 0));
        when(trackService.recentEvents(9L)).thenReturn(List.of(event));

        ApiResponse<List<Map<String, Object>>> response = controller().myEvents();

        Map<String, Object> item = response.getData().get(0);
        assertEquals("stay", item.get("eventType"));
        assertEquals(3000, item.get("durationMs"));
        assertTrue(String.valueOf(item.get("eventTime")).startsWith("2026-12-15T10:00"));
    }

    @Test
    void graphAndRecommendShouldDelegateWithArguments() {
        login(9L);
        InteractionGraphView graph = new InteractionGraphView();
        RecommendationView recommendation = new RecommendationView();
        when(behaviorAnalyticsService.interactionGraph(9L, 7)).thenReturn(graph);
        when(behaviorAnalyticsService.recommend(9L, 3)).thenReturn(List.of(recommendation));

        ApiResponse<InteractionGraphView> graphResponse = controller().graph(7);
        ApiResponse<List<RecommendationView>> recommendResponse = controller().recommend(3);

        assertNotNull(graphResponse.getData());
        assertEquals(1, recommendResponse.getData().size());
    }

    private TrackController controller() {
        return new TrackController(trackService, behaviorAnalyticsService, behaviorEventPublisher);
    }

    private void login(Long userId) {
        AuthContext.set(new LoginPrincipal(userId, "student", "sid-ai",
                Set.of("STUDENT"), Set.of("order:read")));
    }
}
