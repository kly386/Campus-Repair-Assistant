package com.example.campusrepair.dto;

import com.example.campusrepair.entity.LoginRecord;
import lombok.Data;

import java.time.LocalDateTime;

/** 登录日志列表项。 */
@Data
public class LoginLogView {

    private Long id;
    private Long userId;
    private String loginType;
    private String identifier;
    private String ip;
    private String userAgent;
    private String clientFingerprint;
    private Boolean success;
    private String failureReason;
    private LocalDateTime gmtCreate;

    public static LoginLogView from(LoginRecord record) {
        LoginLogView view = new LoginLogView();
        view.id = record.getId();
        view.userId = record.getUserId();
        view.loginType = record.getLoginType();
        view.identifier = record.getIdentifier();
        view.ip = record.getIp();
        view.userAgent = record.getUserAgent();
        view.clientFingerprint = record.getClientFingerprint();
        view.success = record.getSuccess();
        view.failureReason = record.getFailureReason();
        view.gmtCreate = record.getGmtCreate();
        return view;
    }
}
