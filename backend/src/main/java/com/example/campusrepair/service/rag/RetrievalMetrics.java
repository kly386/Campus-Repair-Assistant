package com.example.campusrepair.service.rag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 检索质量离线评估指标（Top-1 / Hit@K / Recall@K / MRR@K / nDCG@K）。
 *
 * <p>口径：一个用例可以有多个相关结果（知识 ID 集合 + 文档分块 ID 集合，按字符串 key 表示）；
 * 命中结果按排名顺序传入，相关结果仅以 key 是否在期望集合中判定（二元相关性）。
 * Recall@K 分母为该用例去重后的相关结果总数；nDCG@K 的理想排序长度取 min(K, 相关总数)。
 * 无相关结果或 K<=0 时所有指标按 0 处理；空用例集合聚合时返回全 0。
 */
public final class RetrievalMetrics {

    private RetrievalMetrics() {
    }

    /** 单个用例的逐位置指标；可按任意 K 计算，无需预先枚举 K。 */
    public record CaseMetrics(String id, int totalRelevant, double top1, List<Integer> relevantRanks) {

        public CaseMetrics {
            Objects.requireNonNull(relevantRanks, "relevantRanks");
            relevantRanks = List.copyOf(relevantRanks);
        }

        /**
         * 计算本用例在 K 下的 Hit@K / Recall@K / MRR@K / nDCG@K；
         * 只统计排名 <= K 的相关结果，MRR 取首个相关结果排名的倒数。
         */
        public AtK at(int k) {
            if (k <= 0 || totalRelevant <= 0) {
                return new AtK(k, 0.0, 0.0, 0.0, 0.0);
            }
            List<Integer> within = new ArrayList<>();
            for (Integer rank : relevantRanks) {
                if (rank != null && rank >= 1 && rank <= k) {
                    within.add(rank);
                }
            }
            double hit = within.isEmpty() ? 0.0 : 1.0;
            double recall = (double) within.size() / totalRelevant;
            double mrr = within.isEmpty() ? 0.0 : 1.0 / within.get(0);
            double dcg = 0.0;
            for (Integer rank : within) {
                dcg += 1.0 / (Math.log(rank + 1.0) / Math.log(2.0));
            }
            int idealLength = Math.min(k, totalRelevant);
            double idcg = 0.0;
            for (int i = 1; i <= idealLength; i++) {
                idcg += 1.0 / (Math.log(i + 1.0) / Math.log(2.0));
            }
            double ndcg = idcg > 0 ? dcg / idcg : 0.0;
            return new AtK(k, hit, recall, mrr, ndcg);
        }
    }

    /** 指定 K 下的单用例指标；k<=0 或无相关结果时全部为 0。 */
    public record AtK(int k, double hit, double recall, double mrr, double ndcg) {
    }

    /** 一组用例的算术平均聚合结果（count 为用例数，各指标为均值）。 */
    public record Aggregate(int count, double top1, double hit, double recall, double mrr, double ndcg) {
    }

    /**
     * 评估单个用例。
     *
     * @param id           用例 ID（可为空）
     * @param rankedKeys   按排名从高到低的检索结果 key（允许为 null，按空处理）
     * @param expectedKeys 期望相关结果 key 集合（重复项按去重后计数）
     */
    public static CaseMetrics evaluate(String id, List<String> rankedKeys, Collection<String> expectedKeys) {
        Set<String> expected = expectedKeys == null ? Set.of() : new LinkedHashSet<>(expectedKeys);
        List<Integer> relevantRanks = new ArrayList<>();
        if (rankedKeys != null) {
            for (int i = 0; i < rankedKeys.size(); i++) {
                if (expected.contains(rankedKeys.get(i))) {
                    relevantRanks.add(i + 1);
                }
            }
        }
        double top1 = relevantRanks.contains(1) ? 1.0 : 0.0;
        return new CaseMetrics(id, expected.size(), top1, relevantRanks);
    }

    /** 聚合一组用例在指定 K 下的平均指标；Top-1 与 K 无关，取所有用例均值。 */
    public static Aggregate aggregate(List<CaseMetrics> cases, int k) {
        if (cases == null || cases.isEmpty()) {
            return new Aggregate(0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }
        int n = cases.size();
        double top1 = 0.0;
        double hit = 0.0;
        double recall = 0.0;
        double mrr = 0.0;
        double ndcg = 0.0;
        for (CaseMetrics item : cases) {
            AtK atK = item.at(k);
            top1 += item.top1();
            hit += atK.hit();
            recall += atK.recall();
            mrr += atK.mrr();
            ndcg += atK.ndcg();
        }
        return new Aggregate(n, top1 / n, hit / n, recall / n, mrr / n, ndcg / n);
    }
}
