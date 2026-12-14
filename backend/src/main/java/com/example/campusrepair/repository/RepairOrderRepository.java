package com.example.campusrepair.repository;

import com.example.campusrepair.entity.RepairOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 报修工单数据访问仓库
 *
 * @Description 报修工单 JPA 数据访问层
 * @Author 开璐瑶
 * @Date 2026-09-22
 * @Version 1.0
 */
@Repository
public interface RepairOrderRepository extends JpaRepository<RepairOrder, Long> {

    /**
     * 按学生ID查询其报修工单
     *
     * @param studentId 学生ID
     * @return 工单列表
     */
    List<RepairOrder> findByStudentId(Long studentId);

    /**
     * 按状态查询报修工单
     *
     * @param status 工单状态
     * @return 工单列表
     */
    List<RepairOrder> findByStatus(String status);
    /** 状态流转时锁定工单行，避免并发请求同时基于旧状态更新。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RepairOrder o WHERE o.id = :id AND o.isDeleted = false")
    Optional<RepairOrder> findByIdForUpdate(@Param("id") Long id);

    /** 管理员进度列表。 */
    List<RepairOrder> findByIsDeletedFalseOrderByGmtCreateDesc();

    /** 学生本人进度列表。 */
    List<RepairOrder> findByStudentIdAndIsDeletedFalseOrderByGmtCreateDesc(Long studentId);

    /**
     * 原子抢单：仅当工单仍无师傅且为 SUBMITTED 时写入派单结果，
     * 并发派单/手工派单靠数据库行级条件裁决，输家影响行数为 0
     *
     * @param id           工单ID
     * @param workerId     师傅ID
     * @param assignScore  派单评分
     * @param assignReason 派单理由
     * @return 影响行数：1 成功，0 竞争失败
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RepairOrder o SET o.workerId = :workerId, o.assignScore = :assignScore, " +
           "o.assignReason = :assignReason, o.status = 'ASSIGNED', " +
           "o.version = COALESCE(o.version, 0) + 1, o.gmtModified = CURRENT_TIMESTAMP " +
           "WHERE o.id = :id AND o.workerId IS NULL AND o.status = 'SUBMITTED'")
    int claimOrder(@Param("id") Long id, @Param("workerId") Long workerId,
                   @Param("assignScore") java.math.BigDecimal assignScore,
                   @Param("assignReason") String assignReason);

    /**
     * 定时任务扫描：已派单（ASSIGNED）但超过阈值仍未接单的工单。
     * gmtModified 由 claimOrder 写入派单时刻，师傅接单后会改成 PENDING_ACCEPT 并刷新该字段，
     * 因此只认 ASSIGNED 状态即可精确表示"派单后一直没点接单"。
     *
     * @param deadline 派单时间上界（now - 超时阈值）
     * @return 超时工单列表，按派单时间从早到晚
     */
    @Query("SELECT o FROM RepairOrder o WHERE o.status = 'ASSIGNED' AND o.workerId IS NOT NULL " +
           "AND o.gmtModified <= :deadline AND o.isDeleted = false ORDER BY o.gmtModified ASC")
    List<RepairOrder> findTimedOutAssignedOrders(@Param("deadline") LocalDateTime deadline);

    /**
     * 原子释放超时派单：仅当工单仍是 ASSIGNED、师傅仍是原师傅、且派单时间早于阈值时才归还到待派池。
     * 多实例集群下两个节点同时跑定时任务，只有一个能 UPDATE 成功（影响行数=1），天然防重复；
     * clearAutomatically 保证随后调用 autoAssign 时JPA能读到最新状态，而不是一级缓存里的旧对象。
     *
     * @param id       工单ID
     * @param workerId 原师傅ID
     * @param deadline 派单时间上界
     * @return 影响行数：1 抢到释放权，0 已被其他节点/操作处理
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RepairOrder o SET o.workerId = NULL, o.assignScore = NULL, o.assignReason = NULL, " +
           "o.status = 'SUBMITTED', o.gmtModified = CURRENT_TIMESTAMP " +
           "WHERE o.id = :id AND o.status = 'ASSIGNED' AND o.workerId = :workerId " +
           "AND o.gmtModified <= :deadline")
    int releaseTimedOutAssignment(@Param("id") Long id, @Param("workerId") Long workerId,
                                  @Param("deadline") LocalDateTime deadline);

    /**
     * 查询师傅在目标时刻 ±1 小时窗口内的活单（冲突检测：维修约 1 小时，重叠即冲突）
     *
     * @param workerId 师傅ID
     * @param start    窗口起点
     * @param end      窗口终点
     * @return 冲突工单列表
     */
    @Query("SELECT o FROM RepairOrder o WHERE o.workerId = :workerId " +
           "AND o.appointmentTime >= :start AND o.appointmentTime < :end " +
           "AND o.status NOT IN :statuses")
    List<RepairOrder> findWorkerConflicts(@Param("workerId") Long workerId,
                                          @Param("start") LocalDateTime start,
                                          @Param("end") LocalDateTime end,
                                          @Param("statuses") List<String> statuses);

    /**
     * 改约冲突检测：与 {@link #findWorkerConflicts} 相同，但排除当前正在改约的工单自身。
     * 否则原预约时间与目标时间落在同一 ±1 小时窗口时，会把工单自己判成冲突。
     *
     * @param workerId       师傅ID
     * @param start          窗口起点
     * @param end            窗口终点
     * @param statuses       视为终态、不再参与冲突的状态
     * @param excludeOrderId 需要排除的工单ID
     * @return 冲突工单列表
     */
    @Query("SELECT o FROM RepairOrder o WHERE o.workerId = :workerId " +
           "AND o.id <> :excludeOrderId " +
           "AND o.appointmentTime >= :start AND o.appointmentTime < :end " +
           "AND o.status NOT IN :statuses")
    List<RepairOrder> findWorkerConflictsExcludingOrder(@Param("workerId") Long workerId,
                                                        @Param("start") LocalDateTime start,
                                                        @Param("end") LocalDateTime end,
                                                        @Param("statuses") List<String> statuses,
                                                        @Param("excludeOrderId") Long excludeOrderId);

    /**
     * 查询师傅名下的工单
     *
     * @param workerId 师傅ID
     * @return 工单列表
     */
    List<RepairOrder> findByWorkerId(Long workerId);

    /**
     * 查询待派单工单：紧急优先、先到先处理
     *
     * @return 工单列表
     */
    List<RepairOrder> findByWorkerIdIsNullAndStatusOrderByEmergencyLevelDescIdAsc(String status);
}