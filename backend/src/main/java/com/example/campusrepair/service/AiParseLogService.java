package com.example.campusrepair.service;

import com.example.campusrepair.entity.AiParseLog;
import com.example.campusrepair.repository.AiParseLogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AiParseLogService {

    private static final Logger log = LoggerFactory.getLogger(AiParseLogService.class);
    private static final int MAX_TEXT = 16000;

    private final AiParseLogRepository repository;
    private final ObjectMapper objectMapper;

    public void create(String parseId, Long userId, String rawRequest, String rawResponse,
                       String parsedResult, String modelVersion, long latencyMs,
                       boolean mock, boolean degraded) {
        // ???????????/??/??/??/????????????
        if (repository == null || parseId == null || parseId.isBlank()) {
            return;
        }
        try {
            AiParseLog row = new AiParseLog();
            row.setParseId(shorten(parseId, 64));
            row.setUserId(userId);
            row.setRawRequest(shorten(rawRequest, MAX_TEXT));
            row.setRawResponse(shorten(rawResponse, MAX_TEXT));
            row.setParsedResult(shorten(parsedResult, MAX_TEXT));
            row.setModelVersion(shorten(modelVersion, 255));
            row.setLatencyMs((int) Math.min(Math.max(latencyMs, 0), Integer.MAX_VALUE));
            row.setIsMock(mock);
            row.setDegraded(degraded);
            row.setGmtCreate(LocalDateTime.now());
            repository.save(row);
        } catch (Exception e) {
            log.warn("AI 解析日志写入失败: {}", e.getMessage());
        }
    }

    public void completeSubmit(Long orderId, String aiParsedInfo) {
        // ??????parseId??????ID?????????????->???
        if (repository == null || aiParsedInfo == null || aiParsedInfo.isBlank()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(aiParsedInfo);
            String parseId = root.path("parseId").asText("");
            if (parseId.isBlank()) {
                return;
            }
            boolean needConfirm = root.path("needConfirm").asBoolean(false);
            boolean userConfirmed = root.path("userConfirmed").asBoolean(false)
                    || root.path("confirmed").asBoolean(false);
            JsonNode edits = root.get("edits");
            String userEdits = edits == null || edits.isNull() ? "" :
                    (edits.isTextual() ? edits.asText() : objectMapper.writeValueAsString(edits));

            repository.findByParseId(parseId).ifPresent(row -> {
                row.setSubmitOrderId(orderId);
                row.setSubmitConfirmed(userConfirmed || !needConfirm);
                row.setUserEdits(shorten(userEdits, MAX_TEXT));
                repository.save(row);
            });
        } catch (Exception e) {
            log.warn("AI 解析提交回写失败: {}", e.getMessage());
        }
    }

    private String shorten(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.replace("\r", " ");
        return text.length() <= max ? text : text.substring(0, max);
    }
}
