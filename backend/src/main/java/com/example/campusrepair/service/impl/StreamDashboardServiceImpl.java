package com.example.campusrepair.service.impl;

import com.example.campusrepair.datasource.Slave;
import com.example.campusrepair.service.StreamDashboardService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实时流计算大屏服务实现
 *
 * @Description 全部为只读查询并走从库（@Slave）。业务指标来自 repair_order，
 *              流指标来自 Flink 结果表；结果表不存在或查询失败时降级为空态，
 *              保证大屏永远可打开、不影响其它页面。
 * @Author 课程作业（Flink 流计算）
 * @Date 2026-11-30
 * @Version 1.0
 */
// 主要是实现“创建业务工单的”逻辑
@Slf4j
@Service
@RequiredArgsConstructor
public class StreamDashboardServiceImpl implements StreamDashboardService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 最近窗口超过该分钟数仍无数据，视为流作业「未启动」 */
    private static final long AVAILABLE_MINUTES = 10;

    private final JdbcTemplate jdbcTemplate;

    @Override
    @Slave
    public Map<String, Object> overview() {
        Map<String, Object> data = new LinkedHashMap<>(16);
        Map<String, Object> summary = new LinkedHashMap<>(8);
        List<Map<String, Object>> trend = new ArrayList<>();
        List<Map<String, Object>> buildingTop = new ArrayList<>();
        List<Map<String, Object>> categoryTop = new ArrayList<>();
        List<Map<String, Object>> statusDistribution = new ArrayList<>();
        List<Map<String, Object>> alerts = new ArrayList<>();
        boolean available = false;
        String updatedAt = null;

        try {
            fillBusinessSummary(summary);
        } catch (Exception e) {
            log.warn("[STREAM] 业务指标查询失败: {}", e.getMessage());
        }

        try {
            java.util.List<Long> lastWindow = jdbcTemplate.queryForList(
                    "SELECT cnt FROM stream_window_stat WHERE stat_type = 'TOTAL' "
                            + "ORDER BY window_start DESC LIMIT 1", Long.class);
            summary.put("lastWindowCount", lastWindow.isEmpty() ? 0L : lastWindow.get(0));

            Object updated = jdbcTemplate.queryForObject(
                    "SELECT MAX(gmt_create) FROM stream_window_stat", Object.class);
            updatedAt = formatDateTime(updated);

            Object timeout = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM stream_timeout_alert "
                            + "WHERE alert_time >= DATE_SUB(NOW(), INTERVAL 24 HOUR)", Long.class);
            summary.put("timeoutCount", timeout == null ? 0L : ((Number) timeout).longValue());

            trend = queryTrend();
            buildingTop = queryTop("BUILDING");
            categoryTop = queryTop("CATEGORY");
            statusDistribution = queryTop("STATUS");
            alerts = queryAlerts();

            LocalDateTime flowTime = toLocalDateTime(updated);
            available = flowTime != null && flowTime.isAfter(LocalDateTime.now().minusMinutes(AVAILABLE_MINUTES));
        } catch (Exception e) {
            log.warn("[STREAM] 结果表不可用（可能未执行 stream-dashboard.sql 或 Flink 未启动）: {}", e.getMessage());
        }

        data.put("available", available);
        data.put("updatedAt", updatedAt);
        data.put("summary", summary);
        data.put("trend", trend);
        data.put("buildingTop", buildingTop);
        data.put("categoryTop", categoryTop);
        data.put("statusDistribution", statusDistribution);
        data.put("alerts", alerts);
        return data;
    }

    private void fillBusinessSummary(Map<String, Object> summary) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT COALESCE(SUM(CASE WHEN status NOT IN ('COMPLETED','CANCELLED') THEN 1 ELSE 0 END), 0) AS onlineOrders, "
                        + "COALESCE(SUM(CASE WHEN gmt_create >= CURDATE() THEN 1 ELSE 0 END), 0) AS todayNew "
                        + "FROM repair_order WHERE is_deleted = 0");
        summary.put("onlineOrders", ((Number) row.get("onlineOrders")).longValue());
        summary.put("todayNew", ((Number) row.get("todayNew")).longValue());
        Double avgSeconds = jdbcTemplate.queryForObject(
                "SELECT AVG(TIMESTAMPDIFF(SECOND, gmt_create, finish_time)) FROM repair_order "
                        + "WHERE status = 'COMPLETED' AND finish_time IS NOT NULL AND gmt_create IS NOT NULL",
                Double.class);
        summary.put("avgFinishMinutes",
                avgSeconds == null ? 0.0 : Math.round(avgSeconds / 6.0) / 10.0);
    }

    /** 最近 30 个 TOTAL 窗口，按时间正序返回 */
    private List<Map<String, Object>> queryTrend() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT window_start, cnt FROM stream_window_stat WHERE stat_type = 'TOTAL' "
                        + "ORDER BY window_start DESC LIMIT 30");
        List<Map<String, Object>> trend = new ArrayList<>(rows.size());
        for (int i = rows.size() - 1; i >= 0; i--) {
            Map<String, Object> row = rows.get(i);
            Map<String, Object> item = new LinkedHashMap<>(2);
            item.put("time", formatTime(row.get("window_start")));
            item.put("value", ((Number) row.get("cnt")).longValue());
            trend.add(item);
        }
        return trend;
    }

    /** 近 1 小时某维度 Top5 */
    private List<Map<String, Object>> queryTop(String statType) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dim_key AS name, SUM(cnt) AS cnt FROM stream_window_stat "
                        + "WHERE stat_type = ? AND window_start >= DATE_SUB(NOW(), INTERVAL 1 HOUR) "
                        + "GROUP BY dim_key ORDER BY cnt DESC LIMIT 5", statType);
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>(2);
            Object name = row.get("name");
            item.put("name", name == null || String.valueOf(name).isEmpty() ? "未知" : String.valueOf(name));
            item.put("value", ((Number) row.get("cnt")).longValue());
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> queryAlerts() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT order_id, building, status, stuck_minutes, alert_time "
                        + "FROM stream_timeout_alert ORDER BY alert_time DESC LIMIT 20");
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>(5);
            item.put("orderId", ((Number) row.get("order_id")).longValue());
            item.put("building", row.get("building") == null ? "未知" : row.get("building"));
            item.put("status", row.get("status"));
            item.put("stuckMinutes", ((Number) row.get("stuck_minutes")).intValue());
            item.put("alertTime", formatDateTime(row.get("alert_time")));
            list.add(item);
        }
        return list;
    }

    private String formatTime(Object value) {
        LocalDateTime dt = toLocalDateTime(value);
        return dt == null ? "" : dt.format(TIME_FMT);
    }

    private String formatDateTime(Object value) {
        LocalDateTime dt = toLocalDateTime(value);
        return dt == null ? null : dt.format(DATETIME_FMT);
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        if (value instanceof java.util.Date date) {
            return new java.sql.Timestamp(date.getTime()).toLocalDateTime();
        }
        try {
            return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }
}
