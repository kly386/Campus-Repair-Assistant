package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.entity.AiAttachment;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AiAttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/api/ai/attachments")
@RequiredArgsConstructor
public class AiAttachmentController {
    private final AiAttachmentService aiAttachmentService;

    @PostMapping("/upload")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<AiAttachment> upload(@RequestParam("file") MultipartFile file) {
        return ApiResponse.success("上传成功", aiAttachmentService.upload(AuthContext.userId(), file));
    }

    @GetMapping("/{id}/url")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, String>> url(@PathVariable Long id) {
        return ApiResponse.success(aiAttachmentService.getSignedUrl(AuthContext.userId(), id));
    }

    @DeleteMapping("/{id}")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        aiAttachmentService.delete(AuthContext.userId(), id);
        return ApiResponse.success("已删除", null);
    }
}
