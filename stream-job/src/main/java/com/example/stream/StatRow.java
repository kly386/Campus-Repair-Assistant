package com.example.stream;

import java.io.Serializable;

/** 窗口聚合结果行（写 stream_window_stat）。 */
public class StatRow implements Serializable {

    private static final long serialVersionUID = 1L;

    public long windowStart;
    public long windowEnd;
    public String statType;
    public String dimKey;
    public long cnt;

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
