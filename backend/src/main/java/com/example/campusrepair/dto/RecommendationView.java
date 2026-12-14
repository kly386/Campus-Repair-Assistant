package com.example.campusrepair.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 推荐结果视图。
 *
 * <p>不只返回知识原文，还返回打分明细与推荐理由，方便前端展示「为什么推荐」，
 * 也为后续替换成 ML/DL 排序模型保留 score/reason 字段。</p>
 */
@Data
public class RecommendationView {

    private Long id;

    private String title;

    private String keyword;

    private String question;

    private String answer;

    private Integer helpful;

    private Long categoryId;

    private String categoryName;

    /** 综合得分：画像行为 + 类别兴趣 + 内容热度 + 新鲜度。 */
    private double score;

    /** 可解释的推荐理由。 */
    private String reason;

    /** 命中的推荐信号，如“近期浏览”“同类别偏好”“高赞”。 */
    private List<String> signals = new ArrayList<>();

    private long clickCnt;

    private long likeCnt;

    private long favoriteCnt;

    private long shareCnt;

    private String lastEventTime;
}
