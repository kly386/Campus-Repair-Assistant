package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/** 错误日志概览统计：总量、今日量、高频错误与近 7 天趋势。 */
@Data
public class ErrorLogStats {

    private long total;
    private long today;
    private List<CodeCount> topCodes;
    private List<DailyCount> daily;

    @Data
    @AllArgsConstructor
    public static class CodeCount {
        private String errorCode;
        private long count;
    }

    @Data
    @AllArgsConstructor
    public static class DailyCount {
        private String day;
        private long count;
    }
}
