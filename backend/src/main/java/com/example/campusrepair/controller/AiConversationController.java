package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.entity.AiConversation;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AiConversationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ai/conversations")
@RequiredArgsConstructor
public class AiConversationController {

    private final AiConversationService aiConversationService;

    @GetMapping
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<AiConversation>> listMine() {
        return ApiResponse.success(aiConversationService.listForUser(AuthContext.userId()));
    }

    @GetMapping("/{id}/messages")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<Map<String, Object>>> messages(@PathVariable Long id) {
        AiConversation conv = aiConversationService.getOwnedConversation(AuthContext.userId(), id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在"));
        return ApiResponse.success(aiConversationService.listMessagesWithAttachments(conv.getUserId(), conv.getId()));
    }

    @PatchMapping("/{id}")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<AiConversation> patch(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        String title = body == null ? null : (body.get("title") == null ? null : String.valueOf(body.get("title")));
        Boolean archived = body == null ? null : (body.get("archived") instanceof Boolean b ? b : null);
        Boolean pinned = body == null ? null : (body.get("pinned") instanceof Boolean b ? b : null);
        AiConversation conv = aiConversationService.patch(AuthContext.userId(), id, title, archived, pinned);
        if (conv == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        return ApiResponse.success("ok", conv);
    }

    @DeleteMapping("/{id}")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        boolean ok = aiConversationService.softDelete(AuthContext.userId(), id);
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        return ApiResponse.success("已删除", null);
    }

    @PostMapping("/{id}/feedback")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<java.util.Map<String, Object>> feedback(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        Long messageId = body == null || body.get("messageId") == null ? null : Long.valueOf(String.valueOf(body.get("messageId")));
        String rating = body == null || body.get("rating") == null ? null : String.valueOf(body.get("rating"));
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String comment = body == null || body.get("comment") == null ? null : String.valueOf(body.get("comment"));
        var fb = aiConversationService.addFeedback(AuthContext.userId(), id, messageId, rating, reason, comment);
        if (fb == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        return ApiResponse.success("ok", java.util.Map.of("id", fb.getId()));
    }
}
