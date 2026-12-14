package com.example.campusrepair.service;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ErrorLogDetailView;
import com.example.campusrepair.dto.ErrorLogQuery;
import com.example.campusrepair.dto.ErrorLogStats;
import com.example.campusrepair.dto.ErrorLogSummaryView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.entity.ErrorLog;
import com.example.campusrepair.logging.TraceContext;
import com.example.campusrepair.repository.ErrorLogRepository;
import com.example.campusrepair.util.RequestLogUtils;
import com.example.campusrepair.util.RequestUtils;
import jakarta.persistence.criteria.Predicate;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 错误日志服务。
 *
 * <p>写入使用 REQUIRES_NEW 独立事务：业务异常导致主事务回滚时日志仍然保留；
 * 日志自身失败只打 warn，绝不影响统一异常响应，避免“记日志把接口再打挂”。</p>
 */
@Slf4j
@Service
public class ErrorLogService {

    public static final String SOURCE_GLOBAL = "GLOBAL_EXCEPTION_HANDLER";
    public static final String SOURCE_AUTH = "AUTH_INTERCEPTOR";

    private static final int MAX_MESSAGE = 1000;
    private static final int MAX_STACK = 8000;
    private static final int MAX_PARAMS = 4000;
    private static final int MAX_QUERY = 1000;
    private static final int MAX_URI = 500;

    private final ErrorLogRepository errorLogRepository;
    private final TransactionTemplate requiresNewTransaction;

    public ErrorLogService(ErrorLogRepository errorLogRepository,
                           PlatformTransactionManager transactionManager) {
        this.errorLogRepository = errorLogRepository;
        this.requiresNewTransaction = new TransactionTemplate(transactionManager);
        this.requiresNewTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 记录一条错误日志。
     *
     * @param ex         异常，可为空（例如只有错误提示）
     * @param httpStatus HTTP 状态码
     * @param errorCode  稳定业务错误码
     * @param message    已转中文、可直接展示的提示
     * @param source     来源，见 {@link #SOURCE_GLOBAL}/{@link #SOURCE_AUTH}
     */
    public void record(Throwable ex, int httpStatus, String errorCode, String message, String source) {
        record(ex, httpStatus, errorCode, message, source, httpStatus >= 500);
    }

    public void record(Throwable ex, int httpStatus, String errorCode, String message,
                       String source, boolean includeStack) {
        try {
            ErrorLog entry = build(ex, httpStatus, errorCode, message, source, includeStack);
            requiresNewTransaction.executeWithoutResult(status -> errorLogRepository.save(entry));
        } catch (Exception logError) {
            log.warn("错误日志落库失败 traceId={}: {}", TraceContext.currentTraceId(), logError.getMessage());
        }
    }

    /** 管理端分页查询。 */
    public PageResult<ErrorLogSummaryView> search(ErrorLogQuery query) {
        ErrorLogQuery safe = query == null ? new ErrorLogQuery() : query;
        int page = Math.max(1, safe.getPage());
        int size = Math.min(100, Math.max(1, safe.getSize()));
        PageRequest pageRequest = PageRequest.of(page - 1, size,
                Sort.by(Sort.Order.desc("gmtCreate"), Sort.Order.desc("id")));
        Page<ErrorLog> result = errorLogRepository.findAll(buildSpec(safe), pageRequest);
        List<ErrorLogSummaryView> items = result.getContent().stream()
                .map(ErrorLogSummaryView::from)
                .toList();
        return PageResult.of(result.getTotalElements(), page, size, items);
    }

    public ErrorLogDetailView detail(Long id) {
        return errorLogRepository.findById(id)
                .map(ErrorLogDetailView::from)
                .orElse(null);
    }

    /** 概览统计。total 跟随筛选条件，today/topCodes/daily 用于快速判断系统健康度。 */
    public ErrorLogStats stats(ErrorLogQuery query) {
        ErrorLogQuery safe = query == null ? new ErrorLogQuery() : query;
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime trendStart = LocalDate.now().minusDays(6).atStartOfDay();

        ErrorLogStats stats = new ErrorLogStats();
        stats.setTotal(errorLogRepository.count(buildSpec(safe)));
        stats.setToday(errorLogRepository.count(
                buildSpec(safe).and((root, cq, cb) -> cb.greaterThanOrEqualTo(root.get("gmtCreate"), todayStart))));

        List<ErrorLogStats.CodeCount> topCodes = new ArrayList<>();
        for (Object[] row : errorLogRepository.countByErrorCodeSince(trendStart, PageRequest.of(0, 5))) {
            topCodes.add(new ErrorLogStats.CodeCount(String.valueOf(row[0]), ((Number) row[1]).longValue()));
        }
        stats.setTopCodes(topCodes);

        List<ErrorLogStats.DailyCount> daily = new ArrayList<>();
        for (Object[] row : errorLogRepository.countDailySince(trendStart)) {
            daily.add(new ErrorLogStats.DailyCount(String.valueOf(row[0]), ((Number) row[1]).longValue()));
        }
        stats.setDaily(daily);
        return stats;
    }

    private Specification<ErrorLog> buildSpec(ErrorLogQuery query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            String keyword = RequestLogUtils.trimToNull(query.getKeyword());
            if (keyword != null) {
                String like = "%" + keyword + "%";
                predicates.add(cb.or(
                        cb.like(root.get("traceId"), like),
                        cb.like(root.get("errorType"), like),
                        cb.like(root.get("message"), like),
                        cb.like(root.get("requestUri"), like),
                        cb.like(root.get("username"), like)));
            }
            String errorCode = RequestLogUtils.trimToNull(query.getErrorCode());
            if (errorCode != null) {
                predicates.add(cb.equal(root.get("errorCode"), errorCode));
            }
            String source = RequestLogUtils.trimToNull(query.getSource());
            if (source != null) {
                predicates.add(cb.equal(root.get("source"), source));
            }
            if (query.getUserId() != null) {
                predicates.add(cb.equal(root.get("userId"), query.getUserId()));
            }
            String ip = RequestLogUtils.trimToNull(query.getIp());
            if (ip != null) {
                predicates.add(cb.like(root.get("ip"), "%" + ip + "%"));
            }
            if (query.getStart() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("gmtCreate"), query.getStart()));
            }
            if (query.getEnd() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("gmtCreate"), query.getEnd()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private ErrorLog build(Throwable ex, int httpStatus, String errorCode, String message,
                           String source, boolean includeStack) {
        ErrorLog entry = new ErrorLog();
        String traceId = TraceContext.currentTraceId();
        entry.setTraceId(traceId == null ? "-" : RequestLogUtils.truncate(traceId, 64));
        entry.setErrorCode(RequestLogUtils.truncate(errorCode, 64));
        entry.setErrorType(ex == null ? null : RequestLogUtils.truncate(ex.getClass().getName(), 200));
        entry.setMessage(RequestLogUtils.truncate(resolveMessage(ex, message), MAX_MESSAGE));
        entry.setStackTrace(includeStack
                ? RequestLogUtils.truncate(RequestLogUtils.stackTrace(ex), MAX_STACK) : null);
        entry.setHttpStatus(httpStatus);
        entry.setSource(RequestLogUtils.truncate(source, 50));
        entry.setUserId(AuthContext.userId());
        entry.setUsername(RequestLogUtils.truncate(AuthContext.username(), 100));

        HttpServletRequest request = RequestLogUtils.currentRequest();
        if (request != null) {
            entry.setRequestMethod(RequestLogUtils.truncate(request.getMethod(), 10));
            entry.setRequestUri(RequestLogUtils.truncate(request.getRequestURI(), MAX_URI));
            entry.setQueryString(RequestLogUtils.truncate(
                    RequestLogUtils.maskQueryString(request.getQueryString()), MAX_QUERY));
            entry.setRequestParams(RequestLogUtils.truncate(
                    RequestLogUtils.maskParams(request.getParameterMap()), MAX_PARAMS));
            entry.setIp(RequestLogUtils.truncate(RequestUtils.clientIp(request), 50));
            entry.setUserAgent(RequestLogUtils.truncate(request.getHeader("User-Agent"), 500));
            Object start = request.getAttribute(TraceContext.START_NANOS_ATTRIBUTE);
            if (start instanceof Long nanos) {
                entry.setDurationMs(Math.max(0, (System.nanoTime() - nanos) / 1_000_000));
            }
        }
        entry.setGmtCreate(LocalDateTime.now());
        return entry;
    }

    private String resolveMessage(Throwable ex, String message) {
        if (message != null && !message.isBlank()) {
            return message;
        }
        if (ex != null && ex.getMessage() != null && !ex.getMessage().isBlank()) {
            return ex.getMessage();
        }
        return ex == null ? null : ex.getClass().getSimpleName();
    }
}
