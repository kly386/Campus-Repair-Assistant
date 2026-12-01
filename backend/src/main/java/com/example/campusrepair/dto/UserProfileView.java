package com.example.campusrepair.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户画像视图
 *
 * @Description 实时特征（内存）与快照（数据库）统一成同一份结构返回，
 *              realtime=true 表示数据来自内存实时累加，false 表示回落数据库快照。
 * @Author 课程作业（任务2）
 * @Date 2026-12-01
 */
@Data
public class UserProfileView {

    private Long userId;

    private Long eventTotal;

    private Long clickCnt;

    private Long likeCnt;

    private Long favoriteCnt;

    private Long shareCnt;

    private Long stayCnt;

    private Long avgStayMs;

    /** 最常交互的对象类型 */
    private String hotTargetType;

    /** 最常访问的页面 */
    private String hotPage;

    /** 高活跃/中活跃/低活跃 */
    private String activeLevel;

    /** 兴趣标签（结构化） */
    private List<String> tags = new ArrayList<>();

    /** 兴趣标签（逗号分隔，供页面直接展示） */
    private String interestTags;

    private LocalDateTime snapshotTime;

    /** true=内存实时值，false=数据库快照 */
    private boolean realtime;
}
