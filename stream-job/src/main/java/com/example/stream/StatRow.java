package com.example.stream;

import java.io.Serializable;

/** 窗口聚合结果行（写 stream_window_stat）。
 * 统计结果看板
 * 对应数据库：stream_window_stat的每一行*/
public class StatRow implements Serializable {

    private static final long serialVersionUID = 1L;

    public long windowStart;   // 窗口开始
    public long windowEnd;     // 窗口结束
    public String statType;    // 类型：TOTAL/BUILDING/CATEGORY/STATUS
    public String dimKey;      // 维度值
    public long cnt;           // 数量

    public StatRow() {
    }

    public StatRow(long windowStart, long windowEnd, String statType, String dimKey, long cnt) {
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.statType = statType;
        this.dimKey = dimKey;
        this.cnt = cnt;
    }
}
