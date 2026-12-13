package com.example.campusrepair.search.model;

import lombok.Builder;
import lombok.Data;

/** 千万级压测数据生成进度。 */
@Data
@Builder(toBuilder = true)
public class BenchStatus {

    private boolean running;
    private long generated;
    private long total;
    private String index;
    private String startedAt;
    private String finishedAt;
    private long elapsedMs;
    private long indexedCount;
    private String message;
    private String error;
}
