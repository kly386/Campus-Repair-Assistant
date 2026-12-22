package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 报修工单实体
 *
 * @Description 报修工单数据实体，对应 repair_order 表（数据项设计 v1.4）
 * @Author 开璐瑶
 * @Date 2026-09-22
 * @Version 1.0
 */
@Entity
@Table(name = "repair_order")
@Data
public class RepairOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_no")
    private String orderNo;

    @Column(name = "idempotency_key")
    private String idempotencyKey;

    @Column(name = "title")
    private String title;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "ai_parsed_info", columnDefinition = "TEXT")
    private String aiParsedInfo;

    @Column(name = "ai_confidence", columnDefinition = "DECIMAL(4,3)")
    private BigDecimal aiConfidence;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(name = "emergency_level")
    private String emergencyLevel;

    @Column(name = "student_id")
    private Long studentId;

    @Column(name = "building")
    private String building;

    @Column(name = "room")
    private String room;
    //工单联系电话+备用电话透明加密
    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "contact_phone")
    private String contactPhone;

    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "backup_phone")
    private String backupPhone;

    @Column(name = "appointment_time")
    private LocalDateTime appointmentTime;

    @Column(name = "worker_id")
    private Long workerId;

    @Column(name = "assign_score")
    private BigDecimal assignScore;

    @Column(name = "assign_reason")
    private String assignReason;

    @Column(name = "status")
    private String status;

    @Column(name = "result", columnDefinition = "TEXT")
    private String result;

    @Column(name = "version")
    private Integer version;

    @Column(name = "is_deleted", columnDefinition = "TINYINT UNSIGNED")
    private Boolean isDeleted = false;

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;

    @Column(name = "finish_time")
    private LocalDateTime finishTime;
}