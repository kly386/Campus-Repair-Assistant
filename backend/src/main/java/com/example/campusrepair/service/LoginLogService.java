package com.example.campusrepair.service;

import com.example.campusrepair.dto.LoginLogQuery;
import com.example.campusrepair.dto.LoginLogStats;
import com.example.campusrepair.dto.LoginLogView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.entity.LoginRecord;
import com.example.campusrepair.repository.LoginRecordRepository;
import com.example.campusrepair.util.RequestLogUtils;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 登录日志查询服务。
 *
 * <p>复用已有 login_record 表，不重复记录；只提供只读查询与统计，
 * 用于审计登录成功/失败、IP 和失败原因，识别撞库与暴力破解。</p>
 */
@Service
@RequiredArgsConstructor
public class LoginLogService {

    private final LoginRecordRepository loginRecordRepository;

    public PageResult<LoginLogView> search(LoginLogQuery query) {
        LoginLogQuery safe = query == null ? new LoginLogQuery() : query;
        int page = Math.max(1, safe.getPage());
        int size = Math.min(100, Math.max(1, safe.getSize()));
        PageRequest pageRequest = PageRequest.of(page - 1, size,
                Sort.by(Sort.Order.desc("gmtCreate"), Sort.Order.desc("id")));
        Page<LoginRecord> result = loginRecordRepository.findAll(buildSpec(safe), pageRequest);
        List<LoginLogView> items = result.getContent().stream()
                .map(LoginLogView::from)
                .toList();
        return PageResult.of(result.getTotalElements(), page, size, items);
    }

    public LoginLogStats stats(LoginLogQuery query) {
        LoginLogQuery safe = query == null ? new LoginLogQuery() : query;
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime trendStart = LocalDate.now().minusDays(6).atStartOfDay();

        LoginLogStats stats = new LoginLogStats();
        stats.setTotal(loginRecordRepository.count(buildSpec(safe)));
        stats.setTodaySuccess(loginRecordRepository.countBySuccessAndGmtCreateGreaterThanEqual(true, todayStart));
        stats.setTodayFailure(loginRecordRepository.countBySuccessAndGmtCreateGreaterThanEqual(false, todayStart));

        List<LoginLogStats.ReasonCount> reasons = new ArrayList<>();
        for (Object[] row : loginRecordRepository.countFailureReasonSince(trendStart, PageRequest.of(0, 5))) {
            reasons.add(new LoginLogStats.ReasonCount(String.valueOf(row[0]), toLong(row[1])));
        }
        stats.setTopFailureReasons(reasons);

        List<LoginLogStats.IpCount> ips = new ArrayList<>();
        for (Object[] row : loginRecordRepository.countFailureIpSince(trendStart, PageRequest.of(0, 5))) {
            ips.add(new LoginLogStats.IpCount(String.valueOf(row[0]), toLong(row[1])));
        }
        stats.setTopFailureIps(ips);

        List<LoginLogStats.DailyCount> daily = new ArrayList<>();
        for (Object[] row : loginRecordRepository.countDailySince(trendStart)) {
            daily.add(new LoginLogStats.DailyCount(
                    String.valueOf(row[0]), toLong(row[1]), toLong(row[2])));
        }
        stats.setDaily(daily);
        return stats;
    }

    private long toLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private Specification<LoginRecord> buildSpec(LoginLogQuery query) {
        return (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            String keyword = RequestLogUtils.trimToNull(query.getKeyword());
            if (keyword != null) {
                String like = "%" + keyword + "%";
                predicates.add(cb.or(
                        cb.like(root.get("identifier"), like),
                        cb.like(root.get("ip"), like),
                        cb.like(root.get("userAgent"), like),
                        cb.like(root.get("failureReason"), like)));
            }
            String loginType = RequestLogUtils.trimToNull(query.getLoginType());
            if (loginType != null) {
                predicates.add(cb.equal(root.get("loginType"), loginType));
            }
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
}
