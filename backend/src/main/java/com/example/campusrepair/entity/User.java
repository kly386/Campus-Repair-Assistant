package com.example.campusrepair.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户实体。
 *
 * <p>保留 {@code role} 字段用于兼容旧业务查询，但真正的授权关系由
 * {@code user_role -> role_permission -> permission} 动态计算。新登录用户会同时写入
 * 旧角色字段和标准 RBAC 关联表，后续可平滑移除旧字段。</p>
 */
@Data
@Entity
@Table(name = "user")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "username", nullable = false, unique = true, length = 50)
    private String username;

    /** 学号（学生唯一标识，非学生为空） */
    @Column(name = "student_no", length = 30)
    private String studentNo;

    /** BCrypt 密码；兼容历史明文，登录成功后自动升级。 */
    @Column(name = "password", nullable = false, length = 100)
    private String password;
    //敏感字段加密
    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "real_name", nullable = false, length = 255)
    private String realName;

    /** 兼容字段：STUDENT / WORKER / ADMIN。 */
    @Column(name = "role", nullable = false, length = 20)
    private String role;

    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "phone", length = 255)
    private String phone;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "phone_hash", length = 64)
    private String phoneHash;

    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "email", length = 255)
    private String email;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "email_hash", length = 64)
    private String emailHash;

    @Convert(converter = com.example.campusrepair.security.AesStringAttributeConverter.class)
    @Column(name = "wx_openid", length = 255)
    private String wxOpenid;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "wx_hash", length = 64)
    private String wxHash;

    /** 账号状态：ACTIVE / LOCKED / DISABLED。 */
    @Column(name = "status", nullable = false, length = 20)
    private String status = "ACTIVE";

    /** 全局令牌版本，可用于一次性吊销某用户全部 Token。 */
    @Column(name = "token_version", nullable = false)
    private Long tokenVersion = 0L;

    @Column(name = "building", length = 50)
    private String building;

    @Column(name = "room", length = 50)
    private String room;

    @Column(name = "is_deleted", nullable = false)
    private Integer isDeleted = 0;

    @Column(name = "last_login_at")
    private LocalDateTime lastLoginAt;

    @Column(name = "gmt_create", insertable = false, updatable = false)
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified", insertable = false, updatable = false)
    private LocalDateTime gmtModified;

    @PrePersist
    @PreUpdate
    public void refreshBlindIndexes() {
        phoneHash = com.example.campusrepair.security.BlindIndexUtil.hmac(
                phone == null ? null : phone.trim());
        emailHash = com.example.campusrepair.security.BlindIndexUtil.hmac(
                email == null ? null : email.trim().toLowerCase());
        wxHash = com.example.campusrepair.security.BlindIndexUtil.hmac(
                wxOpenid == null ? null : wxOpenid.trim());
    }
}