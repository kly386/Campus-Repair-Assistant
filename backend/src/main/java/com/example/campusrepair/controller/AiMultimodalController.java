package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AiMultimodalService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiMultimodalController {

    private final AiMultimodalService aiMultimodalService;

    @PostMapping("/attachments/{id}/analyze")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> analyze(@PathVariable Long id,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        String question = body == null ? null : String.valueOf(body.getOrDefault("question", ""));
        return ApiResponse.success(aiMultimodalService.analyzeImage(AuthContext.userId(), id, question));
    }

    @PostMapping("/attachments/{id}/annotations")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> annotate(@PathVariable Long id,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.success(aiMultimodalService.saveAnnotations(AuthContext.userId(), id, body));
    }

    @PostMapping("/asr/transcribe")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> transcribe(@RequestParam("file") MultipartFile file) {
        return ApiResponse.success(aiMultimodalService.transcribeAudio(AuthContext.userId(), file));
    }

    @GetMapping("/tts/status")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> ttsStatus() {
        return ApiResponse.success(aiMultimodalService.ttsStatus());
    }

    @PostMapping("/video/keyframes")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> keyframes(@RequestParam("file") MultipartFile file) {
        return ApiResponse.success(aiMultimodalService.extractVideoKeyframes(AuthContext.userId(), file));
    }
}
