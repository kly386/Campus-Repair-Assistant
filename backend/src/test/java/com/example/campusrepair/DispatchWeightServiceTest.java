package com.example.campusrepair;

import com.example.campusrepair.entity.SystemConfig;
import com.example.campusrepair.repository.SystemConfigRepository;
import com.example.campusrepair.service.DispatchWeightService;
import com.example.campusrepair.service.DispatchWeightService.DispatchWeights;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DispatchWeightServiceTest {

    @Mock
    private SystemConfigRepository systemConfigRepository;

    @Test
    void shouldReadWeightsFromSystemConfig() {
        when(systemConfigRepository.findByConfigKeyIn(List.of(
                DispatchWeightService.KEY_SPECIALTY, DispatchWeightService.KEY_LOAD,
                DispatchWeightService.KEY_DISTANCE, DispatchWeightService.KEY_URGENCY)))
                .thenReturn(List.of(
                        config(DispatchWeightService.KEY_SPECIALTY, "0.5"),
                        config(DispatchWeightService.KEY_LOAD, "0.2"),
                        config(DispatchWeightService.KEY_DISTANCE, "0.2"),
                        config(DispatchWeightService.KEY_URGENCY, "0.1")));

        DispatchWeights weights = service().current();

        assertEquals(50, weights.specialtyPoints());
        assertEquals(20, weights.loadPoints());
        assertEquals(20, weights.distancePoints());
        assertEquals(10, weights.urgencyPoints());
    }

    @Test
    void shouldFallbackPerKeyWhenValueMissingOrInvalid() {
        when(systemConfigRepository.findByConfigKeyIn(List.of(
                DispatchWeightService.KEY_SPECIALTY, DispatchWeightService.KEY_LOAD,
                DispatchWeightService.KEY_DISTANCE, DispatchWeightService.KEY_URGENCY)))
                .thenReturn(List.of(
                        config(DispatchWeightService.KEY_SPECIALTY, "not-a-number"),
                        config(DispatchWeightService.KEY_DISTANCE, "-0.1"),
                        config(DispatchWeightService.KEY_URGENCY, "0.1")));

        DispatchWeights weights = service().current();

        // specialty/distance 非法回退 0.4/0.2，load 缺失回退 0.3，urgency 使用配置 0.1
        assertEquals(40, weights.specialtyPoints());
        assertEquals(30, weights.loadPoints());
        assertEquals(20, weights.distancePoints());
        assertEquals(10, weights.urgencyPoints());
    }

    @Test
    void shouldNormalizeWhenConfiguredTotalExceedsOne() {
        when(systemConfigRepository.findByConfigKeyIn(List.of(
                DispatchWeightService.KEY_SPECIALTY, DispatchWeightService.KEY_LOAD,
                DispatchWeightService.KEY_DISTANCE, DispatchWeightService.KEY_URGENCY)))
                .thenReturn(List.of(
                        config(DispatchWeightService.KEY_SPECIALTY, "0.4"),
                        config(DispatchWeightService.KEY_LOAD, "0.4"),
                        config(DispatchWeightService.KEY_DISTANCE, "0.4"),
                        config(DispatchWeightService.KEY_URGENCY, "0.4")));

        DispatchWeights weights = service().current();

        // 四项都配 0.4，总和 1.6；按比例归一化后每项 0.25，保证满分仍是 100
        assertEquals(25, weights.specialtyPoints());
        assertEquals(25, weights.loadPoints());
        assertEquals(25, weights.distancePoints());
        assertEquals(25, weights.urgencyPoints());
        assertEquals(0, weights.total().compareTo(java.math.BigDecimal.ONE));
    }

    private DispatchWeightService service() {
        return new DispatchWeightService(systemConfigRepository);
    }

    private SystemConfig config(String key, String value) {
        SystemConfig config = new SystemConfig();
        config.setConfigKey(key);
        config.setConfigValue(value);
        return config;
    }
}
