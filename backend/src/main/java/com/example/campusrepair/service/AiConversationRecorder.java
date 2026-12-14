package com.example.campusrepair.service;

import com.example.campusrepair.entity.AiMessage;

import java.util.List;

public interface AiConversationRecorder {
    String latestAssistantStructuredData(Long userId, String conversationKey);

    AiMessage appendUserMessage(Long userId, String conversationKey, String content,
                                Long diagnosisSessionId, List<Long> attachmentIds);

    AiMessage appendAssistantMessage(Long userId, String conversationKey, String content,
                                     String structuredDataJson, String citationsJson,
                                     Long diagnosisSessionId, String status, String modelInfo);
}
