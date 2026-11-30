package com.example.campusrepair.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/** 服务评价实体，对应 order_evaluation，一单一评。 */
@Data
@Entity
@Table(name = "order_evaluation")
public class OrderEvaluation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "student_id", nullable = false)
    private Long studentId;

    @Column(name = "worker_id")
    private Long workerId;

    @Column(name = "score", nullable = false)
    private Integer score;

    @Column(name = "comment", length = 500)
    private String comment;

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
