package com.example.campusrepair.repository;

import com.example.campusrepair.entity.Notification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 站内通知数据访问。 */
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findTop50ByUserIdOrderByGmtCreateDescIdDesc(Long userId);

    long countByUserIdAndIsReadFalse(Long userId);

    /** 将指定用户的全部未读通知原子标记为已读，返回更新条数。 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Notification n SET n.isRead = true, n.gmtModified = :now " +
           "WHERE n.userId = :userId AND n.isRead = false")
    int markAllRead(@Param("userId") Long userId, @Param("now") LocalDateTime now);
}