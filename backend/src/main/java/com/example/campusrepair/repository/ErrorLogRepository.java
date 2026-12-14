package com.example.campusrepair.repository;

import com.example.campusrepair.entity.ErrorLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 错误日志数据访问：列表查询走 Specification 动态拼条件，统计走聚合 SQL。 */
public interface ErrorLogRepository extends JpaRepository<ErrorLog, Long>,
        JpaSpecificationExecutor<ErrorLog> {

    long countByGmtCreateGreaterThanEqual(LocalDateTime since);

    /** 最近一段时间按错误码聚合，用于管理页顶部“高频错误”。 */
    @Query("""
            select e.errorCode, count(e)
            from ErrorLog e
            where e.gmtCreate >= :since and e.errorCode is not null
            group by e.errorCode
            order by count(e) desc
            """)
    List<Object[]> countByErrorCodeSince(@Param("since") LocalDateTime since, Pageable pageable);

    /** 最近一段时间按天聚合，用于趋势图。 */
    @Query(value = """
            select date(gmt_create) as day, count(*) as total
            from error_log
            where gmt_create >= :since
            group by date(gmt_create)
            order by day
            """, nativeQuery = true)
    List<Object[]> countDailySince(@Param("since") LocalDateTime since);
}
