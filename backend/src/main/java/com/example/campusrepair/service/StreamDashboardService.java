package com.example.campusrepair.service;

import java.util.Map;

/**
 * 实时流计算大屏服务
 *
 * @Description 只读 Flink 结果表（stream_window_stat / stream_timeout_alert），
 *              不影响既有 DashboardService；结果表缺失时降级为空态，永不抛异常。
 * @Author 课程作业（Flink 流计算）
 * @Date 2026-11-30
 * @Version 1.0
 */
//接口定义：只申明了一个方法
public interface StreamDashboardService {

    /**
     * 实时流计算总览：指标卡、窗口趋势、维度 Top、超时预警。
     *
     * @return 大屏数据 Map
     */
    Map<String, Object> overview();
}
