package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/** 操作日志概览统计：总量、今日量、失败量、高频接口与近 7 天成功/失败趋势。 */
@Data
public class OperationLogStats {

    private long total;
    private long today;
    private long todayFailures;
    private List<ApiCount> topApis;
    private List<DailyCount> daily;

    @Data
    @AllArgsConstructor
    public static class ApiCount {
        private String apiCode;
        private long count;
    }

    @Data
    @AllArgsConstructor
    public static class DailyCount {
        private String day;
        private long success;
        private long failure;
    }
}
