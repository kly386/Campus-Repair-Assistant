package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户交互图视图。
 *
 * <p>节点包含用户、页面、知识条目、工单等资源；边表示“用户点击/浏览了资源”、
 * “资源出现在某个页面”等关系，权重来自行为次数与行为类型权重。
 * 前端可直接用 ECharts graph 渲染，后续也可作为图神经网络（GNN）的输入。</p>
 */
@Data
public class InteractionGraphView {

    private Long userId;

    private int days;

    private List<Node> nodes = new ArrayList<>();

    private List<Edge> edges = new ArrayList<>();

    private List<TopTarget> topTargets = new ArrayList<>();

    @Data
    @AllArgsConstructor
    public static class Node {
        /** 形如 user:1、page:/orders、knowledge:12。 */
        private String id;
        private String name;
        /** user/page/knowledge/order/repair。 */
        private String category;
        private long weight;
    }

    @Data
    @AllArgsConstructor
    public static class Edge {
        private String source;
        private String target;
        /** interaction/pageview/context。 */
        private String type;
        private long weight;
        private long count;
    }

    @Data
    @AllArgsConstructor
    public static class TopTarget {
        private String targetType;
        private Long targetId;
        private String label;
        private long count;
        private long weight;
    }
}
