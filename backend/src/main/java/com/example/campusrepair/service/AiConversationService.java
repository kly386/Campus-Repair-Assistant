package com.example.campusrepair.service;

import com.example.campusrepair.entity.AiConversation;
import com.example.campusrepair.entity.AiMessage;
import com.example.campusrepair.repository.AiConversationRepository;
import com.example.campusrepair.repository.AiMessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiConversationService implements AiConversationRecorder {

    private final AiConversationRepository conversationRepository;
    private final AiMessageRepository messageRepository;
    private final com.example.campusrepair.repository.AiMessageAttachmentRepository messageAttachmentRepository;
    private final com.example.campusrepair.repository.AiAttachmentRepository attachmentRepository;
    private final com.example.campusrepair.repository.AiConversationFeedbackRepository feedbackRepository;

    public AiConversation ensureConversation(Long userId, String conversationKey, String firstQuestion) {
        if (userId == null) return null;
        String key = normalizeKey(conversationKey);
        LocalDateTime now = LocalDateTime.now();
        try {
            if (key != null) {
                Optional<AiConversation> existing = conversationRepository.findByUserIdAndConversationKeyAndDeletedAtIsNull(userId, key);
                if (existing.isPresent()) return existing.get();
            }
            AiConversation c = new AiConversation();
            c.setUserId(userId);
            c.setConversationKey(key);
            c.setTitle(buildTitle(firstQuestion));
            c.setChannel("WEB");
            c.setPinned(false);
            c.setArchived(false);
            c.setFavorited(false);
            c.setLastMessageAt(now);
            c.setLastMessagePreview(abbrev(firstQuestion, 255));
            c.setGmtCreate(now);
            c.setGmtModified(now);
            return conversationRepository.save(c);
        } catch (Exception e) {
            // 并发下唯一键冲突时回查一次；任何失败都不影响主诊断链路
            if (key != null) {
                try {
                    return conversationRepository.findByUserIdAndConversationKeyAndDeletedAtIsNull(userId, key).orElse(null);
                } catch (Exception ignore) { /* ignore */ }
            }
            log.warn("ensureConversation failed, degrade silently: {}", e.getMessage());
            return null;
        }
    }

    public AiMessage appendUserMessage(Long userId, String conversationKey, String content, Long diagnosisSessionId) {
        return appendUserMessage(userId, conversationKey, content, diagnosisSessionId, null);
    }

    @Override
    public AiMessage appendUserMessage(Long userId, String conversationKey, String content,
                                       Long diagnosisSessionId, java.util.List<Long> attachmentIds) {
        AiConversation conv = ensureConversation(userId, conversationKey, content);
        if (conv == null) return null;
        try {
            LocalDateTime now = LocalDateTime.now();
            AiMessage m = new AiMessage();
            m.setConversationId(conv.getId());
            m.setUserId(userId);
            m.setRole("USER");
            m.setContent(content);
            m.setMessageType("TEXT");
            m.setDiagnosisSessionId(diagnosisSessionId);
            m.setStatus("COMPLETED");
            m.setGmtCreate(now);
            m.setGmtModified(now);
            AiMessage saved = messageRepository.save(m);
            linkAttachments(userId, saved.getId(), attachmentIds);
            touchConversation(conv, content, now);
            return saved;
        } catch (Exception e) {
            log.warn("appendUserMessage failed: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public AiMessage appendAssistantMessage(Long userId, String conversationKey, String content,
                                            String structuredDataJson, String citationsJson,
                                            Long diagnosisSessionId, String status, String modelInfo) {
        AiConversation conv = ensureConversation(userId, conversationKey, content);
        if (conv == null) return null;
        try {
            LocalDateTime now = LocalDateTime.now();
            AiMessage m = new AiMessage();
            m.setConversationId(conv.getId());
            m.setUserId(userId);
            m.setRole("ASSISTANT");
            m.setContent(content);
            m.setMessageType("TEXT");
            m.setStructuredData(structuredDataJson);
            m.setCitations(citationsJson);
            m.setDiagnosisSessionId(diagnosisSessionId);
            m.setStatus(status == null ? "COMPLETED" : status);
            m.setModelInfo(modelInfo);
            m.setGmtCreate(now);
            m.setGmtModified(now);
            AiMessage saved = messageRepository.save(m);
            touchConversation(conv, content, now);
            return saved;
        } catch (Exception e) {
            log.warn("appendAssistantMessage failed: {}", e.getMessage());
            return null;
        }
    }

    public List<AiConversation> listForUser(Long userId) {
        return conversationRepository.findByUserIdAndDeletedAtIsNullOrderByLastMessageAtDesc(userId);
    }

    @Override
    public String latestAssistantStructuredData(Long userId, String conversationKey) {
        String key = normalizeKey(conversationKey);
        if (userId == null || key == null) return null;
        try {
            return conversationRepository.findByUserIdAndConversationKeyAndDeletedAtIsNull(userId, key)
                    .flatMap(conversation -> messageRepository
                            .findFirstByConversationIdAndUserIdAndRoleOrderByGmtCreateDescIdDesc(
                                    conversation.getId(), userId, "ASSISTANT"))
                    .map(AiMessage::getStructuredData)
                    .orElse(null);
        } catch (Exception e) {
            log.warn("load latest assistant state failed: {}", e.getMessage());
            return null;
        }
    }

    public List<AiMessage> listMessages(Long userId, Long conversationId) {
        return messageRepository.findByConversationIdAndUserIdOrderByGmtCreateAsc(conversationId, userId);
    }

    public List<Map<String, Object>> listMessagesWithAttachments(Long userId, Long conversationId) {
        List<AiMessage> messages = listMessages(userId, conversationId);
        if (messages.isEmpty()) return List.of();
        List<Long> ids = messages.stream().map(AiMessage::getId).filter(java.util.Objects::nonNull).toList();
        List<com.example.campusrepair.entity.AiMessageAttachment> rels = ids.isEmpty() ? List.of() : messageAttachmentRepository.findByMessageIdIn(ids);
        java.util.Map<Long, List<Long>> msgToAtt = new java.util.HashMap<>();
        for (com.example.campusrepair.entity.AiMessageAttachment rel : rels) {
            msgToAtt.computeIfAbsent(rel.getMessageId(), k -> new java.util.ArrayList<>()).add(rel.getAttachmentId());
        }
        List<Long> attIds = rels.stream().map(com.example.campusrepair.entity.AiMessageAttachment::getAttachmentId).filter(java.util.Objects::nonNull).distinct().toList();
        java.util.Map<Long, com.example.campusrepair.entity.AiAttachment> attMap = new java.util.HashMap<>();
        if (!attIds.isEmpty()) {
            for (com.example.campusrepair.entity.AiAttachment a : attachmentRepository.findAllById(attIds)) attMap.put(a.getId(), a);
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (AiMessage m : messages) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("conversationId", m.getConversationId());
            row.put("role", m.getRole());
            row.put("content", m.getContent());
            row.put("structured", m.getStructuredData());
            row.put("citations", m.getCitations());
            row.put("diagnosisSessionId", m.getDiagnosisSessionId());
            row.put("status", m.getStatus());
            row.put("errorMessage", m.getErrorMessage());
            row.put("gmtCreate", m.getGmtCreate());
            List<Long> aids = msgToAtt.getOrDefault(m.getId(), List.of());
            List<Map<String, Object>> atts = new java.util.ArrayList<>();
            for (Long aid : aids) {
                com.example.campusrepair.entity.AiAttachment a = attMap.get(aid);
                if (a == null) continue;
                Map<String, Object> am = new java.util.LinkedHashMap<>();
                am.put("id", a.getId());
                am.put("originalFilename", a.getOriginalFilename());
                am.put("mimeType", a.getMimeType());
                am.put("mediaType", a.getMediaType());
                am.put("fileSize", a.getFileSize());
                atts.add(am);
            }
            row.put("attachments", atts);
            out.add(row);
        }
        return out;
    }

    public Optional<AiConversation> getOwnedConversation(Long userId, Long conversationId) {
        return conversationRepository.findByIdAndUserIdAndDeletedAtIsNull(conversationId, userId);
    }

    public AiConversation rename(Long userId, Long conversationId, String title) {
        return patch(userId, conversationId, title, null, null);
    }


    public com.example.campusrepair.entity.AiConversationFeedback addFeedback(Long userId, Long conversationId, Long messageId, String rating, String reason, String comment) {
        AiConversation conv = getOwnedConversation(userId, conversationId).orElse(null);
        if (conv == null) return null;
        if (messageId != null && messageRepository
                .findByIdAndConversationIdAndUserId(messageId, conversationId, userId).isEmpty()) {
            return null;
        }
        com.example.campusrepair.entity.AiConversationFeedback fb = new com.example.campusrepair.entity.AiConversationFeedback();
        fb.setConversationId(conv.getId());
        fb.setMessageId(messageId);
        fb.setUserId(userId);
        fb.setRating(rating == null ? null : abbrev(rating.trim().toUpperCase(), 10));
        fb.setReason(abbrev(reason, 255));
        fb.setComment(comment == null ? null : comment.trim());
        fb.setGmtCreate(LocalDateTime.now());
        return feedbackRepository.save(fb);
    }
    public AiConversation patch(Long userId, Long conversationId, String title, Boolean archived, Boolean pinned) {
        AiConversation conv = getOwnedConversation(userId, conversationId).orElse(null);
        if (conv == null) return null;
        if (title != null) {
            String t = abbrev(title, 100);
            if (t != null && !t.isBlank()) conv.setTitle(t);
        }
        if (archived != null) conv.setArchived(archived);
        if (pinned != null) conv.setPinned(pinned);
        conv.setGmtModified(LocalDateTime.now());
        return conversationRepository.save(conv);
    }

    public boolean softDelete(Long userId, Long conversationId) {
        AiConversation conv = getOwnedConversation(userId, conversationId).orElse(null);
        if (conv == null) return false;
        conv.setDeletedAt(LocalDateTime.now());
        conv.setGmtModified(LocalDateTime.now());
        conversationRepository.save(conv);
        return true;
    }

    private void touchConversation(AiConversation conv, String preview, LocalDateTime now) {
        try {
            conv.setLastMessageAt(now);
            conv.setLastMessagePreview(abbrev(preview, 255));
            conv.setGmtModified(now);
            // 首条消息后如果标题还是默认/空，可用预览更新
            if (conv.getTitle() == null || conv.getTitle().isBlank() || "新会话".equals(conv.getTitle())) {
                conv.setTitle(buildTitle(preview));
            }
            conversationRepository.save(conv);
        } catch (Exception e) {
            log.warn("touchConversation failed: {}", e.getMessage());
        }
    }

    private String buildTitle(String text) {
        String t = abbrev(text, 30);
        return (t == null || t.isBlank()) ? "新会话" : t;
    }

    private String normalizeKey(String key) {
        if (key == null) return null;
        String t = key.trim();
        if (t.isEmpty()) return null;
        return t.length() > 64 ? t.substring(0, 64) : t;
    }

    private void linkAttachments(Long userId, Long messageId, java.util.List<Long> attachmentIds) {
        if (messageId == null || attachmentIds == null || attachmentIds.isEmpty()) return;
        for (Long aid : attachmentIds) {
            if (aid == null) continue;
            try {
                if (attachmentRepository.findByIdAndUserId(aid, userId).isEmpty()) {
                    log.warn("Skipping attachment link for unavailable or unowned attachment id={}", aid);
                    continue;
                }
                com.example.campusrepair.entity.AiMessageAttachment rel = new com.example.campusrepair.entity.AiMessageAttachment();
                rel.setMessageId(messageId);
                rel.setAttachmentId(aid);
                rel.setGmtCreate(LocalDateTime.now());
                messageAttachmentRepository.save(rel);
            } catch (Exception e) {
                log.warn("link attachment failed msg={} att={}: {}", messageId, aid, e.getMessage());
            }
        }
    }

    private String abbrev(String text, int max) {
        if (text == null) return null;
        String clean = text.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return null;
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
