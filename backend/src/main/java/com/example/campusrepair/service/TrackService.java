package com.example.campusrepair.service;

import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.dto.UserProfileView;
import com.example.campusrepair.entity.TrackEvent;

import java.util.List;

/**
 * 行为埋点与实时特征服务
 *
 * @Description 埋点明细落库 + 内存原子累加（实时特征）+ 定时快照落库。
 * @Author 课程作业（任务2）
 * @Date 2026-12-01
 */
public interface TrackService {

    /** 上报一条埋点：明细入库并实时累加到内存特征。 */
    void report(Long userId, TrackEventRequest request);

    /** 读取画像：优先内存实时值，未命中回落数据库快照。 */
    UserProfileView profile(Long userId);

    /** 最近 20 条埋点，用于页面自查数据是否正确采集。 */
    List<TrackEvent> recentEvents(Long userId);
}
