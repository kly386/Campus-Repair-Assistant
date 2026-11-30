package com.example.campusrepair.repository;

import com.example.campusrepair.entity.OrderEvaluation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 服务评价数据访问。 */
public interface OrderEvaluationRepository extends JpaRepository<OrderEvaluation, Long> {

    Optional<OrderEvaluation> findByOrderId(Long orderId);

    boolean existsByOrderId(Long orderId);

    List<OrderEvaluation> findByStudentIdOrderByGmtCreateDescIdDesc(Long studentId);

    List<OrderEvaluation> findByWorkerIdOrderByGmtCreateDescIdDesc(Long workerId);
}
