package com.example.campusrepair.repository;

import com.example.campusrepair.entity.OrderStatusLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 工单状态日志数据访问。 */
public interface OrderStatusLogRepository extends JpaRepository<OrderStatusLog, Long> {

    List<OrderStatusLog> findByOrderIdOrderByGmtCreateAscIdAsc(Long orderId);

    Optional<OrderStatusLog> findByOrderIdAndRequestKey(Long orderId, String requestKey);
}