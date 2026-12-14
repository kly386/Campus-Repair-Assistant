package com.example.campusrepair.service;

import com.example.campusrepair.dto.BehaviorOverviewView;
import com.example.campusrepair.dto.InteractionGraphView;
import com.example.campusrepair.dto.RecommendationView;
import com.example.campusrepair.entity.UserProfile;
import com.example.campusrepair.repository.UserProfileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 行为分析与推荐服务。
 *
 * <p>所有统计都从旁路表 track_event / user_profile 读取，不修改业务数据。
 * 推荐采用「可解释的规则打分」：画像行为权重 + 类别兴趣 + 内容热度 + 新鲜度，
 * 后续可把 {@link #score} 的输入换成 ML/DL 模型输出，接口结构保持不变。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorAnalyticsService {

    private static final int DEFAULT_DAYS = 7;
    private static final int MAX_DAYS = 90;

    private final JdbcTemplate jdbcTemplate;

    private final UserProfileRepository userProfileRepository;

    // ------------------------------------------------------------------
    // 当前用户：交互图
    // ------------------------------------------------------------------

    /**
     * 构建当前用户的交互图。
     *
     * <p>节点：用户、页面、知识条目/工单等资源；边：用户→资源（行为权重）、
     * 用户→页面（访问次数）、页面→资源（页面上下文）。</p>
     */
    public InteractionGraphView interactionGraph(Long userId, int days) {
        InteractionGraphView view = new InteractionGraphView();
        view.setUserId(userId);
        int window = normalizeDays(days);
        view.setDays(window);
        if (userId == null) {
            return view;
        }
        LocalDateTime since = LocalDateTime.now().minusDays(window);

        long totalEvents = queryLong(
                "SELECT COUNT(*) FROM track_event WHERE user_id = ? AND event_time >= ?",
                userId, since);
        view.getNodes().add(new InteractionGraphView.Node(
                "user:" + userId, "我", "user", Math.max(1, totalEvents)));

        List<Map<String, Object>> targetRows = jdbcTemplate.queryForList("""
                SELECT target_type, target_id, COUNT(*) AS cnt,
                       SUM(CASE event_type
                               WHEN 'like' THEN 4
                               WHEN 'favorite' THEN 5
                               WHEN 'share' THEN 6
                               ELSE 1 END) AS weight,
                       MAX(event_time) AS last_time
                FROM track_event
                WHERE user_id = ? AND event_time >= ?
                  AND target_type IS NOT NULL AND target_id IS NOT NULL
                GROUP BY target_type, target_id
                ORDER BY weight DESC, cnt DESC
                LIMIT 12
                """, userId, since);

        Map<Long, String> knowledgeLabels = resolveLabels(
                "knowledge_base", "COALESCE(NULLIF(title, ''), keyword)", collectIds(targetRows, "knowledge"));
        Map<Long, String> orderLabels = resolveLabels(
                "repair_order", "CONCAT(order_no, ' · ', title)",
                mergeIds(collectIds(targetRows, "order"), collectIds(targetRows, "repair")));

        for (Map<String, Object> row : targetRows) {
            String type = normalizeType(stringValue(row.get("target_type")));
            Long targetId = longValue(row.get("target_id"));
            if (type == null || targetId == null) {
                continue;
            }
            long count = longValue(row.get("cnt"));
            long weight = Math.max(1, longValue(row.get("weight")));
            String label = labelOf(type, targetId, knowledgeLabels, orderLabels);
            String nodeId = type + ":" + targetId;
            view.getNodes().add(new InteractionGraphView.Node(nodeId, label, type, weight));
            view.getEdges().add(new InteractionGraphView.Edge(
                    "user:" + userId, nodeId, "interaction", weight, count));
            view.getTopTargets().add(new InteractionGraphView.TopTarget(
                    type, targetId, label, count, weight));
        }

        List<Map<String, Object>> pageRows = jdbcTemplate.queryForList("""
                SELECT page, COUNT(*) AS cnt
                FROM track_event
                WHERE user_id = ? AND event_time >= ? AND page IS NOT NULL
                GROUP BY page
                ORDER BY cnt DESC
                LIMIT 8
                """, userId, since);
        Set<String> pageNodeIds = new LinkedHashSet<>();
        for (Map<String, Object> row : pageRows) {
            String page = stringValue(row.get("page"));
            if (page == null) {
                continue;
            }
            long count = longValue(row.get("cnt"));
            String nodeId = "page:" + page;
            pageNodeIds.add(nodeId);
            view.getNodes().add(new InteractionGraphView.Node(nodeId, page, "page", count));
            view.getEdges().add(new InteractionGraphView.Edge(
                    "user:" + userId, nodeId, "pageview", count, count));
        }

        // 页面 → 资源：同一页面下发生的交互，构成“在哪个页面看了什么”的上下文边
        List<Map<String, Object>> contextRows = jdbcTemplate.queryForList("""
                SELECT page, target_type, target_id, COUNT(*) AS cnt
                FROM track_event
                WHERE user_id = ? AND event_time >= ?
                  AND page IS NOT NULL AND target_type IS NOT NULL AND target_id IS NOT NULL
                GROUP BY page, target_type, target_id
                ORDER BY cnt DESC
                LIMIT 20
                """, userId, since);
        for (Map<String, Object> row : contextRows) {
            String page = stringValue(row.get("page"));
            String type = normalizeType(stringValue(row.get("target_type")));
            Long targetId = longValue(row.get("target_id"));
            if (page == null || type == null || targetId == null) {
                continue;
            }
            String pageNode = "page:" + page;
            String targetNode = type + ":" + targetId;
            if (pageNodeIds.contains(pageNode)) {
                long count = longValue(row.get("cnt"));
                view.getEdges().add(new InteractionGraphView.Edge(
                        pageNode, targetNode, "context", count, count));
            }
        }
        return view;
    }

    // ------------------------------------------------------------------
    // 当前用户：画像驱动推荐
    // ------------------------------------------------------------------

    /**
     * 基于行为日志的推荐打分。
     *
     * <p>打分 = 内容热度（helpful 对数） + 个人行为（点击/点赞/收藏/分享加权）
     * + 类别偏好（同类别历史交互） + 新鲜度。返回 score 与 reason，
     * 让推荐结果可解释、可调参，也方便后续替换成学习排序模型。</p>
     */
    public List<RecommendationView> recommend(Long userId, int limit) {
        int size = Math.min(20, Math.max(1, limit));
        LocalDateTime since = LocalDateTime.now().minusDays(90);
        Map<Long, Long> categoryAffinity = categoryAffinity(userId, since);

        List<Map<String, Object>> rows;
        try {
            rows = jdbcTemplate.queryForList("""
                    SELECT k.id, k.title, k.keyword, k.question, k.answer, k.helpful,
                           k.category_id, k.gmt_create, c.name AS category_name,
                           COALESCE(SUM(CASE WHEN e.event_type = 'click' THEN 1 ELSE 0 END), 0) AS click_cnt,
                           COALESCE(SUM(CASE WHEN e.event_type = 'like' THEN 1 ELSE 0 END), 0) AS like_cnt,
                           COALESCE(SUM(CASE WHEN e.event_type = 'favorite' THEN 1 ELSE 0 END), 0) AS favorite_cnt,
                           COALESCE(SUM(CASE WHEN e.event_type = 'share' THEN 1 ELSE 0 END), 0) AS share_cnt,
                           MAX(e.event_time) AS last_event
                    FROM knowledge_base k
                    LEFT JOIN repair_category c ON c.id = k.category_id
                    LEFT JOIN track_event e
                           ON e.user_id = ? AND e.target_type = 'knowledge'
                          AND e.target_id = k.id AND e.event_time >= ?
                    WHERE k.is_deleted = 0 AND k.review_status = 'APPROVED'
                    GROUP BY k.id, c.name
                    ORDER BY k.helpful DESC, k.id DESC
                    LIMIT 80
                    """, userId, since);
        } catch (Exception e) {
            log.warn("[ANALYTICS] 推荐召回失败（可能知识库为空）: {}", e.getMessage());
            return Collections.emptyList();
        }

        List<RecommendationView> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            RecommendationView item = new RecommendationView();
            item.setId(longValue(row.get("id")));
            item.setTitle(stringValue(row.get("title")));
            item.setKeyword(stringValue(row.get("keyword")));
            item.setQuestion(stringValue(row.get("question")));
            item.setAnswer(stringValue(row.get("answer")));
            item.setHelpful(intValue(row.get("helpful")));
            item.setCategoryId(longValue(row.get("category_id")));
            item.setCategoryName(stringValue(row.get("category_name")));
            item.setClickCnt(longValue(row.get("click_cnt")));
            item.setLikeCnt(longValue(row.get("like_cnt")));
            item.setFavoriteCnt(longValue(row.get("favorite_cnt")));
            item.setShareCnt(longValue(row.get("share_cnt")));
            Timestamp lastEvent = timestampValue(row.get("last_event"));
            item.setLastEventTime(lastEvent == null ? null : lastEvent.toLocalDateTime().toString());

            long categoryCount = item.getCategoryId() == null
                    ? 0L : categoryAffinity.getOrDefault(item.getCategoryId(), 0L);
            long interactions = item.getClickCnt() + item.getLikeCnt()
                    + item.getFavoriteCnt() + item.getShareCnt();
            long daysSince = daysSince(row.get("gmt_create"));

            double score = Math.log1p(item.getHelpful() == null ? 0 : item.getHelpful()) * 1.5
                    + item.getClickCnt() * 1.0
                    + item.getLikeCnt() * 3.0
                    + item.getFavoriteCnt() * 4.0
                    + item.getShareCnt() * 5.0
                    + Math.log1p(categoryCount) * 4.0
                    + (daysSince <= 7 ? 2.0 : daysSince <= 30 ? 1.0 : 0.0);
            if (interactions > 0) {
                score += 1.5;
            }
            item.setScore(Math.round(score * 100) / 100.0);

            List<String> signals = new ArrayList<>();
            String reason;
            if (item.getFavoriteCnt() > 0) {
                signals.add("已收藏");
                reason = "你收藏过这条知识";
            } else if (item.getLikeCnt() > 0) {
                signals.add("已点赞");
                reason = "你点赞过这条知识";
            } else if (item.getClickCnt() > 0) {
                signals.add("近期浏览");
                reason = "你最近浏览过这条知识";
            } else if (categoryCount > 0) {
                signals.add("同类别偏好");
                reason = "你常看「" + (item.getCategoryName() == null ? "同类" : item.getCategoryName()) + "」相关内容";
            } else if (item.getHelpful() != null && item.getHelpful() >= 10) {
                signals.add("高赞");
                reason = "被很多同学评价为有帮助";
            } else {
                reason = "为你精选的知识";
            }
            if (categoryCount > 0 && !signals.contains("同类别偏好")) {
                signals.add("同类别偏好");
            }
            if (daysSince <= 7) {
                signals.add("新上线");
            }
            if (signals.isEmpty()) {
                signals.add("精选");
            }
            item.setSignals(signals);
            item.setReason(reason);
            result.add(item);
        }

        result.sort(Comparator
                .comparingDouble(RecommendationView::getScore).reversed()
                .thenComparing(item -> item.getHelpful() == null ? 0 : item.getHelpful(),
                        Comparator.reverseOrder())
                .thenComparing(RecommendationView::getId, Comparator.reverseOrder()));
        return result.stream().limit(size).toList();
    }

    // ------------------------------------------------------------------
    // 管理端：行为分析总览
    // ------------------------------------------------------------------

    public BehaviorOverviewView overview(int days) {
        int window = normalizeDays(days);
        LocalDateTime since = LocalDateTime.now().minusDays(window - 1L).toLocalDate().atStartOfDay();

        BehaviorOverviewView view = new BehaviorOverviewView();
        view.setDays(window);

        view.setTotalEvents(queryLong(
                "SELECT COUNT(*) FROM track_event WHERE event_time >= ?", since));
        view.setActiveUsers(queryLong(
                "SELECT COUNT(DISTINCT user_id) FROM track_event WHERE event_time >= ?", since));
        view.setTodayEvents(queryLong(
                "SELECT COUNT(*) FROM track_event WHERE event_time >= ?",
                LocalDate.now().atStartOfDay()));
        view.setAvgStayMs(queryLong(
                "SELECT COALESCE(AVG(duration_ms), 0) FROM track_event "
                        + "WHERE event_type = 'stay' AND duration_ms > 0 AND event_time >= ?", since));

        try {
            List<Map<String, Object>> typeRows = jdbcTemplate.queryForList("""
                    SELECT event_type, COUNT(*) AS cnt
                    FROM track_event
                    WHERE event_time >= ?
                    GROUP BY event_type
                    ORDER BY cnt DESC
                    """, since);
            for (Map<String, Object> row : typeRows) {
                String type = stringValue(row.get("event_type"));
                long count = longValue(row.get("cnt"));
                view.getTypeStats().add(new BehaviorOverviewView.TypeStat(type, count));
                switch (type == null ? "" : type) {
                    case "click" -> view.setClickCnt(count);
                    case "like" -> view.setLikeCnt(count);
                    case "favorite" -> view.setFavoriteCnt(count);
                    case "share" -> view.setShareCnt(count);
                    case "stay" -> view.setStayCnt(count);
                    default -> {
                        // pageview / impression 只计入总事件
                    }
                }
            }

            for (Map<String, Object> row : jdbcTemplate.queryForList("""
                    SELECT DATE(event_time) AS day, COUNT(*) AS events, COUNT(DISTINCT user_id) AS users
                    FROM track_event
                    WHERE event_time >= ?
                    GROUP BY DATE(event_time)
                    ORDER BY day
                    """, since)) {
                view.getDaily().add(new BehaviorOverviewView.DailyStat(
                        stringValue(row.get("day")),
                        longValue(row.get("events")),
                        longValue(row.get("users"))));
            }

            for (Map<String, Object> row : jdbcTemplate.queryForList("""
                    SELECT page, COUNT(*) AS cnt, COUNT(DISTINCT user_id) AS users
                    FROM track_event
                    WHERE event_time >= ? AND page IS NOT NULL
                    GROUP BY page
                    ORDER BY cnt DESC
                    LIMIT 10
                    """, since)) {
                view.getTopPages().add(new BehaviorOverviewView.PageStat(
                        stringValue(row.get("page")),
                        longValue(row.get("cnt")),
                        longValue(row.get("users"))));
            }

            List<Map<String, Object>> targetRows = jdbcTemplate.queryForList("""
                    SELECT target_type, target_id, COUNT(*) AS cnt, COUNT(DISTINCT user_id) AS users
                    FROM track_event
                    WHERE event_time >= ? AND target_type IS NOT NULL AND target_id IS NOT NULL
                    GROUP BY target_type, target_id
                    ORDER BY cnt DESC
                    LIMIT 10
                    """, since);
            Map<Long, String> knowledgeLabels = resolveLabels(
                    "knowledge_base", "COALESCE(NULLIF(title, ''), keyword)", collectIds(targetRows, "knowledge"));
            Map<Long, String> orderLabels = resolveLabels(
                    "repair_order", "CONCAT(order_no, ' · ', title)",
                    mergeIds(collectIds(targetRows, "order"), collectIds(targetRows, "repair")));
            for (Map<String, Object> row : targetRows) {
                String type = normalizeType(stringValue(row.get("target_type")));
                Long targetId = longValue(row.get("target_id"));
                if (type == null || targetId == null) {
                    continue;
                }
                view.getTopTargets().add(new BehaviorOverviewView.TargetStat(
                        type, targetId, labelOf(type, targetId, knowledgeLabels, orderLabels),
                        longValue(row.get("cnt")), longValue(row.get("users"))));
            }

            Map<Long, UserProfile> profiles = loadProfiles();
            for (Map<String, Object> row : jdbcTemplate.queryForList("""
                    SELECT e.user_id, u.username, COUNT(*) AS total,
                           SUM(CASE WHEN e.event_type = 'click' THEN 1 ELSE 0 END) AS click_cnt,
                           SUM(CASE WHEN e.event_type = 'like' THEN 1 ELSE 0 END) AS like_cnt,
                           SUM(CASE WHEN e.event_type = 'favorite' THEN 1 ELSE 0 END) AS favorite_cnt,
                           SUM(CASE WHEN e.event_type = 'share' THEN 1 ELSE 0 END) AS share_cnt
                    FROM track_event e
                    LEFT JOIN user u ON u.id = e.user_id
                    WHERE e.event_time >= ?
                    GROUP BY e.user_id, u.username
                    ORDER BY total DESC
                    LIMIT 10
                    """, since)) {
                Long userId = longValue(row.get("user_id"));
                UserProfile profile = profiles.get(userId);
                view.getTopUsers().add(new BehaviorOverviewView.UserStat(
                        userId,
                        stringValue(row.get("username")),
                        longValue(row.get("total")),
                        longValue(row.get("click_cnt")),
                        longValue(row.get("like_cnt")),
                        longValue(row.get("favorite_cnt")),
                        longValue(row.get("share_cnt")),
                        profile == null ? null : profile.getActiveLevel(),
                        profile == null ? null : profile.getInterestTags()));
            }

            view.setTopTags(buildTagStats(profiles.values()));
        } catch (Exception e) {
            log.warn("[ANALYTICS] 行为分析聚合失败: {}", e.getMessage());
        }
        return view;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private Map<Long, Long> categoryAffinity(Long userId, LocalDateTime since) {
        Map<Long, Long> result = new HashMap<>();
        if (userId == null) {
            return result;
        }
        try {
            for (Map<String, Object> row : jdbcTemplate.queryForList("""
                    SELECT k.category_id, COUNT(*) AS cnt
                    FROM track_event e
                    JOIN knowledge_base k ON k.id = e.target_id
                    WHERE e.user_id = ? AND e.target_type = 'knowledge'
                      AND e.event_time >= ? AND k.category_id IS NOT NULL
                    GROUP BY k.category_id
                    """, userId, since)) {
                Long categoryId = longValue(row.get("category_id"));
                if (categoryId != null) {
                    result.put(categoryId, longValue(row.get("cnt")));
                }
            }
        } catch (Exception e) {
            log.warn("[ANALYTICS] 类别偏好统计失败 user={}: {}", userId, e.getMessage());
        }
        return result;
    }

    private Map<Long, UserProfile> loadProfiles() {
        try {
            return userProfileRepository.findAll().stream()
                    .collect(Collectors.toMap(UserProfile::getUserId, profile -> profile, (a, b) -> a));
        } catch (Exception e) {
            log.warn("[ANALYTICS] 画像快照读取失败: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    private List<BehaviorOverviewView.TagStat> buildTagStats(Collection<UserProfile> profiles) {
        Map<String, Long> counter = new LinkedHashMap<>();
        for (UserProfile profile : profiles) {
            String tags = profile.getInterestTags();
            if (tags == null || tags.isBlank()) {
                continue;
            }
            for (String tag : tags.split(",")) {
                String normalized = tag.trim();
                if (!normalized.isEmpty()) {
                    counter.merge(normalized, 1L, Long::sum);
                }
            }
        }
        return counter.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(12)
                .map(entry -> new BehaviorOverviewView.TagStat(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Map<Long, String> resolveLabels(String table, String labelExpression, Collection<Long> ids) {
        Map<Long, String> result = new HashMap<>();
        if (ids == null || ids.isEmpty()) {
            return result;
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT id, " + labelExpression + " AS label FROM " + table
                + " WHERE id IN (" + placeholders + ")";
        try {
            for (Map<String, Object> row : jdbcTemplate.queryForList(sql, ids.toArray())) {
                Long id = longValue(row.get("id"));
                if (id != null) {
                    result.put(id, stringValue(row.get("label")));
                }
            }
        } catch (Exception e) {
            log.warn("[ANALYTICS] 资源标签解析失败 table={}: {}", table, e.getMessage());
        }
        return result;
    }

    private String labelOf(String type, Long targetId,
                           Map<Long, String> knowledgeLabels, Map<Long, String> orderLabels) {
        String label = switch (type) {
            case "knowledge" -> knowledgeLabels.get(targetId);
            case "order", "repair" -> orderLabels.get(targetId);
            default -> null;
        };
        if (label == null || label.isBlank()) {
            label = type + " #" + targetId;
        }
        return label;
    }

    private List<Long> collectIds(List<Map<String, Object>> rows, String targetType) {
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String type = normalizeType(stringValue(row.get("target_type")));
            Long id = longValue(row.get("target_id"));
            if (targetType.equals(type) && id != null && !ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private List<Long> mergeIds(List<Long> first, List<Long> second) {
        Set<Long> merged = new LinkedHashSet<>(first);
        merged.addAll(second);
        return new ArrayList<>(merged);
    }

    private int normalizeDays(int days) {
        if (days <= 0) {
            return DEFAULT_DAYS;
        }
        return Math.min(days, MAX_DAYS);
    }

    private String normalizeType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase();
        return normalized.length() > 20 ? normalized.substring(0, 20) : normalized;
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private long queryLong(String sql, Object... args) {
        try {
            Number value = jdbcTemplate.queryForObject(sql, Number.class, args);
            return value == null ? 0L : value.longValue();
        } catch (Exception e) {
            log.warn("[ANALYTICS] 聚合查询失败: {}", e.getMessage());
            return 0L;
        }
    }

    private int intValue(Object value) {
        Long longValue = longValue(value);
        return longValue == null ? 0 : longValue.intValue();
    }

    private Timestamp timestampValue(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp;
        }
        if (value instanceof LocalDateTime dateTime) {
            return Timestamp.valueOf(dateTime);
        }
        return null;
    }

    private long daysSince(Object value) {
        Timestamp timestamp = timestampValue(value);
        if (timestamp == null) {
            return Long.MAX_VALUE;
        }
        return Math.max(0, ChronoUnit.DAYS.between(timestamp.toLocalDateTime(), LocalDateTime.now()));
    }
}
