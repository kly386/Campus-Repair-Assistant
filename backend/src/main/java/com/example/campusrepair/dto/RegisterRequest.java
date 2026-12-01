package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 账号密码注册请求
 *
 * @Description 自助注册入口，注册成功后默认分配 STUDENT 角色；密码使用 BCrypt 存储。
 * @Author 课程作业
 * @Date 2026-11-30
 * @Version 1.0
 */
@Data
public class RegisterRequest {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 4, max = 50, message = "用户名长度需在 4~50 位之间")
    private String username;

    @NotBlank(message = "学号不能为空")
    @Pattern(regexp = "^[0-9A-Za-z]{4,30}$", message = "学号需为 4~30 位字母或数字")
    private String studentNo;

    @NotBlank(message = "姓名不能为空")
    @Size(max = 50, message = "姓名长度不能超过 50 个字符")
    @Pattern(regexp = "^[\\u4e00-\\u9fa5·]{2,20}$", message = "真实姓名需为 2~20 个中文字符")
    private String realName;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 32, message = "密码长度需在 6~32 位之间")
    private String password;

    @NotBlank(message = "请再次输入密码")
    private String confirmPassword;

    @NotBlank(message = "captchaId 不能为空")
    private String captchaId;

    @NotBlank(message = "图形验证码不能为空")
    private String captchaCode;
}
