package com.example.campusrepair.service;

import com.example.campusrepair.entity.SystemConfig;
import com.example.campusrepair.repository.SystemConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 调度评分权重配置。
 *
 * <p>四项权重来自 system_config，config_value 为 0~1 的占比（例如 0.4 表示 40 分）。
 * 每次自动派单开始时读取一次，因此管理员改完配置后下一次派单立即生效，无需重启。
 * 单项缺失/格式非法时回退到默认值；总和大于 1 时按比例归一化，保证满分仍为 100。</p>
 *
 * @Author 开璐瑶
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchWeightService {

    public static final String KEY_SPECIALTY = "dispatch.weight.specialty";
    public static final String KEY_LOAD = "dispatch.weight.load";
    public static final String KEY_DISTANCE = "dispatch.weight.distance";
    public static final String KEY_URGENCY = "dispatch.weight.urgency";

    /** 与改动前的硬编码 40/30/20/10 完全一致，配置缺失时按此兜底。 */
    private static final DispatchWeights DEFAULTS = new DispatchWeights(
            new BigDecimal("0.4"), new BigDecimal("0.3"),
            new BigDecimal("0.2"), new BigDecimal("0.1"));

    private final SystemConfigRepository systemConfigRepository;

    /** 读取当前生效权重（占比），供派单评分和管理端展示使用。 */
    public DispatchWeights current() {
        List<String> keys = List.of(KEY_SPECIALTY, KEY_LOAD, KEY_DISTANCE, KEY_URGENCY);
        Map<String, String> values = new HashMap<>();
        for (SystemConfig config : systemConfigRepository.findByConfigKeyIn(keys)) {
            values.putIfAbsent(config.getConfigKey(), config.getConfigValue());
        }

        DispatchWeights weights = new DispatchWeights(
                parse(values.get(KEY_SPECIALTY), DEFAULTS.specialty(), KEY_SPECIALTY),
                parse(values.get(KEY_LOAD), DEFAULTS.load(), KEY_LOAD),
                parse(values.get(KEY_DISTANCE), DEFAULTS.distance(), KEY_DISTANCE),
                parse(values.get(KEY_URGENCY), DEFAULTS.urgency(), KEY_URGENCY));

        BigDecimal total = weights.total();
        if (total.compareTo(BigDecimal.ONE) > 0) {
            log.warn("[派单权重] 配置总和 {} 超过 1，按比例归一化后使用", total.toPlainString());
            return weights.normalized(total);
        }
        return weights;
    }

    private BigDecimal parse(String raw, BigDecimal fallback, String key) {
        if (!StringUtils.hasText(raw)) {
            return fallback;
        }
        try {
            BigDecimal value = new BigDecimal(raw.trim());
            if (value.signum() < 0) {
                throw new NumberFormatException("权重不能为负数");
            }
            return value;
        } catch (NumberFormatException e) {
            log.warn("[派单权重] 配置 {} 的值 '{}' 非法，回退为 {}", key, raw,
                    fallback.toPlainString());
            return fallback;
        }
    }

    /** 四项占比；specialty/load/distance/urgency 之和建议为 1。 */
    public record DispatchWeights(BigDecimal specialty, BigDecimal load,
                                  BigDecimal distance, BigDecimal urgency) {

        public BigDecimal total() {
            return specialty.add(load).add(distance).add(urgency);
        }

        /** 占比换算成百分制分值，四舍五入到整数。 */
        public int specialtyPoints() {
            return points(specialty);
        }

        public int loadPoints() {
            return points(load);
        }

        public int distancePoints() {
            return points(distance);
        }

        public int urgencyPoints() {
            return points(urgency);
        }

        public DispatchWeights normalized(BigDecimal total) {
            return new DispatchWeights(divide(specialty, total), divide(load, total),
                    divide(distance, total), divide(urgency, total));
        }

        private static int points(BigDecimal fraction) {
            return fraction.multiply(BigDecimal.valueOf(100))
                    .setScale(0, RoundingMode.HALF_UP).intValue();
        }

        private static BigDecimal divide(BigDecimal value, BigDecimal total) {
            return value.divide(total, 6, RoundingMode.HALF_UP);
        }
    }
}
