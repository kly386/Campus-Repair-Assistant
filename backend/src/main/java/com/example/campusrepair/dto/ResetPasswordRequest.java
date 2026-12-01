package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 忘记密码重置请求（学生）：学号 + 姓名 + 图形验证码校验身份后重置密码。
 *
 * @Description 不依赖短信/邮箱，避免外部发送成本；重置成功后建议重新登录。
 * @Author 课程作业
 * @Date 2026-11-30
 * @Version 1.0
 */
@Data
public class ResetPasswordRequest {

    @NotBlank(message = "学号不能为空")
    private String studentNo;

    @NotBlank(message = "姓名不能为空")
    private String realName;

    @NotBlank(message = "新密码不能为空")
    @Size(min = 6, max = 32, message = "密码长度需在 6~32 位之间")
    private String password;

    @NotBlank(message = "请再次输入新密码")
    private String confirmPassword;

    @NotBlank(message = "captchaId 不能为空")
    private String captchaId;

    @NotBlank(message = "图形验证码不能为空")
    private String captchaCode;
}
