package com.example.campusrepair.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/** 登录日志概览：总量、今日成功/失败、失败原因、失败 IP 与近 7 天趋势。 */
@Data
public class LoginLogStats {

    private long total;
    private long todaySuccess;
    private long todayFailure;
    private List<ReasonCount> topFailureReasons;
    private List<IpCount> topFailureIps;
    private List<DailyCount> daily;

    @Data
    @AllArgsConstructor
    public static class ReasonCount {
        private String reason;
        private long count;
    }

    @Data
    @AllArgsConstructor
    public static class IpCount {
        private String ip;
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
