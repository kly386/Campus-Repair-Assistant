package com.example.campusrepair.repository;

import com.example.campusrepair.entity.DiagnosisSession;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 自助诊断会话数据访问
 *
 * @Description 基础 CRUD 之外追加统计查询：热门问题（按 question 分组计数）、
 *              自助解决率、未命中数——把采集的数据真正消费起来。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 1.1
 */
public interface DiagnosisSessionRepository extends JpaRepository<DiagnosisSession, Long> {

    /** 已自助解决数（用于解决率分子） */
    long countByIsSolvedTrue();

    /** 已反馈数（is_solved 非空，用于解决率分母；未反馈不算"没解决"） */
    long countByIsSolvedIsNotNull();

    /** 同一对话、同一用户最近 3 轮 Q/A，按时间倒序；多轮上下文注入用 */
    List<DiagnosisSession> findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
            String conversationId, Long userId);

    /** 未命中数：排除用户主动中止，否则中止会被冤枉算成"知识库没匹配上" */
    long countByMatchedKbIdIsNullAndAbortedFalse();

    /** 用户主动中止数（点停止 / 连接断开），统计报表单独一类 */
    long countByAbortedTrue();

    /** 热门问题 Top-N：按问题文本分组计数降序 */
    @Query("select s.question, count(s) from DiagnosisSession s group by s.question order by count(s) desc")
    List<Object[]> findHotQuestions(Pageable pageable);

    /**
     * 反馈状态条件更新（P0 幂等修复）：仅当 is_solved 与目标值不同时才落库。
     * 返回受影响行数：1 = 状态发生翻转（可据此调整 helpful 计数）；
     * 0 = 重复提交同一状态或并发下已被抢写，调用方应视为幂等成功、不再计数。
     * 归属校验一并写入 WHERE，避免绕过服务层的越权反馈。
     */
    @Modifying
    @Query("""
            UPDATE DiagnosisSession s
            SET s.isSolved = :solved, s.gmtModified = :now
            WHERE s.id = :id AND s.userId = :userId
              AND (s.isSolved IS NULL OR s.isSolved <> :solved)
            """)
    int updateSolvedIfChanged(@Param("id") Long id,
                              @Param("userId") Long userId,
                              @Param("solved") boolean solved,
                              @Param("now") LocalDateTime now);
}
