package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Entity
@Table(name = "ai_conversation")
@Data
public class AiConversation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 前端传入的会话键（UUID/字符串），兼容现有 diagnosis_session.conversation_id */
    @Column(name = "conversation_key", length = 64)
    private String conversationKey;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "channel", nullable = false, length = 20)
    private String channel;

    @Column(name = "pinned", nullable = false)
    private Boolean pinned;

    @Column(name = "archived", nullable = false)
    private Boolean archived;

    @Column(name = "favorited", nullable = false)
    private Boolean favorited;

    @Column(name = "last_message_at")
    private LocalDateTime lastMessageAt;

    @Column(name = "last_message_preview", length = 255)
    private String lastMessagePreview;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
