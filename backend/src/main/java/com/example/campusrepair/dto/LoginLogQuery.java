package com.example.campusrepair.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/** 登录日志查询条件。 */
@Data
public class LoginLogQuery {

    /** 模糊匹配账号 / IP / UA / 失败原因。 */
    private String keyword;

    /** PASSWORD / SMS / EMAIL / WECHAT / REFRESH。 */
    private String loginType;

    private Long userId;

    private String ip;

    /** 只查成功或只查失败。 */
    private Boolean success;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime start;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime end;

    private int page = 1;

    private int size = 20;
}
