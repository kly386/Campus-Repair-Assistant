package com.example.campusrepair.repository;

import com.example.campusrepair.entity.LoginRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 登录日志数据访问：查询复用 login_record，统计用于识别暴力破解与异常登录。 */
public interface LoginRecordRepository extends JpaRepository<LoginRecord, Long>,
        JpaSpecificationExecutor<LoginRecord> {

    long countByGmtCreateGreaterThanEqual(LocalDateTime since);

    long countBySuccessAndGmtCreateGreaterThanEqual(boolean success, LocalDateTime since);

    /** 最近一段时间按天聚合成功/失败数量。 */
    @Query(value = """
            select date(gmt_create) as day,
                   sum(case when success = 1 then 1 else 0 end) as success_count,
                   sum(case when success = 0 then 1 else 0 end) as failure_count
            from login_record
            where gmt_create >= :since
            group by date(gmt_create)
            order by day
            """, nativeQuery = true)
    List<Object[]> countDailySince(@Param("since") LocalDateTime since);

    /** 最近一段时间失败原因聚合，用于攻击识别与登录体验排查。 */
    @Query("""
            select l.failureReason, count(l)
            from LoginRecord l
            where l.gmtCreate >= :since and l.success = false and l.failureReason is not null
            group by l.failureReason
            order by count(l) desc
            """)
    List<Object[]> countFailureReasonSince(@Param("since") LocalDateTime since,
                                           org.springframework.data.domain.Pageable pageable);

    /** 最近一段时间失败次数最多的 IP，便于识别撞库/暴力破解来源。 */
    @Query("""
            select l.ip, count(l)
            from LoginRecord l
            where l.gmtCreate >= :since and l.success = false and l.ip is not null
            group by l.ip
            order by count(l) desc
            """)
    List<Object[]> countFailureIpSince(@Param("since") LocalDateTime since,
                                       org.springframework.data.domain.Pageable pageable);
}
