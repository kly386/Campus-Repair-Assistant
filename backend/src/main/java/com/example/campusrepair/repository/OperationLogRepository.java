package com.example.campusrepair.repository;

import com.example.campusrepair.entity.OperationLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 操作日志数据访问：列表走 Specification 动态条件，统计走聚合查询。 */
public interface OperationLogRepository extends JpaRepository<OperationLog, Long>,
        JpaSpecificationExecutor<OperationLog> {

    long countByGmtCreateGreaterThanEqual(LocalDateTime since);

    long countBySuccessFalseAndGmtCreateGreaterThanEqual(LocalDateTime since);

    /** 最近一段时间按接口聚合，用于定位高频接口。 */
    @Query("""
            select o.apiCode, count(o)
            from OperationLog o
            where o.gmtCreate >= :since and o.apiCode is not null
            group by o.apiCode
            order by count(o) desc
            """)
    List<Object[]> countByApiCodeSince(@Param("since") LocalDateTime since,
                                       org.springframework.data.domain.Pageable pageable);

    /** 最近一段时间按天聚合成功/失败数量，用于趋势图。 */
    @Query(value = """
            select date(gmt_create) as day,
                   sum(case when success = 1 then 1 else 0 end) as success_count,
                   sum(case when success = 0 then 1 else 0 end) as failure_count
            from operation_log
            where gmt_create >= :since
            group by date(gmt_create)
            order by day
            """, nativeQuery = true)
    List<Object[]> countDailySince(@Param("since") LocalDateTime since);
}
