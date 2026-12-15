package com.example.stream;

import java.io.Serializable;

/**
 * 用户画像实时特征结果行（写 user_profile）。
 *
 * <p>对应数据库 user_profile 表的一行，由 ProfileProcessFunction 按 userId 聚合后产出。
 * 字段与 docs/sql/track-profile.sql 里的 user_profile 表保持一致。</p>
 */
public class UserProfileRow implements Serializable {

    private static final long serialVersionUID = 1L;

    public Long userId;          // 用户ID
    public long eventTotal;      // 总事件数
    public long clickCnt;        // 点击次数
    public long likeCnt;         // 点赞次数
    public long favoriteCnt;     // 收藏次数
    public long shareCnt;        // 分享次数
    public long stayCnt;         // 停留样本数
    public long stayTotalMs;     // 停留总时长(毫秒)
    public long avgStayMs;       // 平均停留时长(毫秒)
    public String hotTargetType; // 最常交互的对象类型
    public String hotPage;       // 最常访问的页面
    public String activeLevel;   // 活跃度: 高活跃/中活跃/低活跃
    public String interestTags;  // 兴趣标签，逗号分隔

    public UserProfileRow() {
    }
}
