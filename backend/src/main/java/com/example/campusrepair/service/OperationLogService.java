package com.example.campusrepair.service;

import com.example.campusrepair.dto.OperationLogDetailView;
import com.example.campusrepair.dto.OperationLogQuery;
import com.example.campusrepair.dto.OperationLogStats;
import com.example.campusrepair.dto.OperationLogSummaryView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.entity.OperationLog;
import com.example.campusrepair.logging.TraceContext;
import com.example.campusrepair.repository.OperationLogRepository;
import com.example.campusrepair.util.RequestLogUtils;
import jakarta.persistence.criteria.Predicate;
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
 * 操作日志服务。
 *
 * <p>写入使用 REQUIRES_NEW 独立事务并吞掉自身异常：接口本身失败或主事务回滚时日志仍然保留，
 * 日志表异常也不会把正常接口打挂。</p>
 */
@Slf4j
@Service
public class OperationLogService {

    private final OperationLogRepository operationLogRepository;
    private final TransactionTemplate requiresNewTransaction;

    public OperationLogService(OperationLogRepository operationLogRepository,
                               PlatformTransactionManager transactionManager) {
        this.operationLogRepository = operationLogRepository;
        this.requiresNewTransaction = new TransactionTemplate(transactionManager);
        this.requiresNewTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 记录一次接口调用。字段由拦截器清洗好后传入。 */
    public void record(OperationLog entry) {
        try {
            requiresNewTransaction.executeWithoutResult(status -> operationLogRepository.save(entry));
        } catch (Exception logError) {
            log.warn("操作日志落库失败 traceId={}: {}",
                    TraceContext.currentTraceId(), logError.getMessage());
        }
    }

    /** 管理端分页查询。 */
    public PageResult<OperationLogSummaryView> search(OperationLogQuery query) {
        OperationLogQuery safe = query == null ? new OperationLogQuery() : query;
        int page = Math.max(1, safe.getPage());
        int size = Math.min(100, Math.max(1, safe.getSize()));
        PageRequest pageRequest = PageRequest.of(page - 1, size,
                Sort.by(Sort.Order.desc("gmtCreate"), Sort.Order.desc("id")));
        Page<OperationLog> result = operationLogRepository.findAll(buildSpec(safe), pageRequest);
        List<OperationLogSummaryView> items = result.getContent().stream()
                .map(OperationLogSummaryView::from)
                .toList();
        return PageResult.of(result.getTotalElements(), page, size, items);
    }

    public OperationLogDetailView detail(Long id) {
        return operationLogRepository.findById(id)
                .map(OperationLogDetailView::from)
                .orElse(null);
    }

    /** 概览统计。 */
    public OperationLogStats stats(OperationLogQuery query) {
        OperationLogQuery safe = query == null ? new OperationLogQuery() : query;
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime trendStart = LocalDate.now().minusDays(6).atStartOfDay();

        OperationLogStats stats = new OperationLogStats();
        stats.setTotal(operationLogRepository.count(buildSpec(safe)));
        stats.setToday(operationLogRepository.countByGmtCreateGreaterThanEqual(todayStart));
        stats.setTodayFailures(
                operationLogRepository.countBySuccessFalseAndGmtCreateGreaterThanEqual(todayStart));

        List<OperationLogStats.ApiCount> topApis = new ArrayList<>();
        for (Object[] row : operationLogRepository.countByApiCodeSince(trendStart, PageRequest.of(0, 5))) {
            topApis.add(new OperationLogStats.ApiCount(String.valueOf(row[0]), ((Number) row[1]).longValue()));
        }
        stats.setTopApis(topApis);

        List<OperationLogStats.DailyCount> daily = new ArrayList<>();
        for (Object[] row : operationLogRepository.countDailySince(trendStart)) {
            daily.add(new OperationLogStats.DailyCount(
                    String.valueOf(row[0]),
                    toLong(row[1]),
                    toLong(row[2])));
        }
        stats.setDaily(daily);
        return stats;
    }

    private long toLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private Specification<OperationLog> buildSpec(OperationLogQuery query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            String keyword = RequestLogUtils.trimToNull(query.getKeyword());
            if (keyword != null) {
                String like = "%" + keyword + "%";
                predicates.add(cb.or(
                        cb.like(root.get("traceId"), like),
                        cb.like(root.get("apiCode"), like),
                        cb.like(root.get("apiPath"), like),
                        cb.like(root.get("username"), like),
                        cb.like(root.get("resourceId"), like),
                        cb.like(root.get("pagePath"), like)));
            }
            addEqual(predicates, cb, root, "apiCode", query.getApiCode());
            addEqual(predicates, cb, root, "resourceType", query.getResourceType());
            addEqual(predicates, cb, root, "resourceId", query.getResourceId());
            addEqual(predicates, cb, root, "pagePath", query.getPagePath());
            if (query.getUserId() != null) {
                predicates.add(cb.equal(root.get("userId"), query.getUserId()));
            }
            String ip = RequestLogUtils.trimToNull(query.getIp());
            if (ip != null) {
                predicates.add(cb.like(root.get("ip"), "%" + ip + "%"));
            }
            if (query.getSuccess() != null) {
                predicates.add(cb.equal(root.get("success"), query.getSuccess()));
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

    private void addEqual(List<Predicate> predicates,
                          jakarta.persistence.criteria.CriteriaBuilder cb,
                          jakarta.persistence.criteria.Root<OperationLog> root,
                          String field, String value) {
        String normalized = RequestLogUtils.trimToNull(value);
        if (normalized != null) {
            predicates.add(cb.equal(root.get(field), normalized));
        }
    }
}
