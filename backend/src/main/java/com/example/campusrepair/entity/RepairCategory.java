package com.example.campusrepair.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 故障类别实体
 *
 * @Description 对应 repair_category 表；报修工单、师傅专长均引用类别ID。
 *              管理端维护名称、编码、描述与是否可自助解决；删除为软删除（is_deleted），
 *              避免历史工单的 category_id 悬空。
 * @Author 钟心茹
 * @Date 2026-12-01
 * @Version 1.0
 */
@Entity
@Table(name = "repair_category")
@Data
public class RepairCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    /** 类别编码: WATER_ELECTRIC/NETWORK/FURNITURE/OTHER */
    @Column(name = "code", length = 30)
    private String code;

    @Column(name = "description", length = 200)
    private String description;

    @Column(name = "parent_id")
    private Long parentId;

    /** 是否可自助解决: 1是/0否 */
    @Column(name = "is_self_fix", nullable = false)
    private Integer isSelfFix = 0;

    @Column(name = "is_deleted", nullable = false)
    private Integer isDeleted = 0;

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
