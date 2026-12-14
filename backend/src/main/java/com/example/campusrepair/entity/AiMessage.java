package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Entity
@Table(name = "ai_message")
@Data
public class AiMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "role", nullable = false, length = 20)
    private String role;

    @Column(name = "content", columnDefinition = "TEXT")
    private String content;

    @Column(name = "message_type", nullable = false, length = 20)
    private String messageType;

    @Column(name = "structured_data", columnDefinition = "JSON")
    private String structuredData;

    @Column(name = "citations", columnDefinition = "JSON")
    private String citations;

    @Column(name = "diagnosis_session_id")
    private Long diagnosisSessionId;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "model_info", length = 255)
    private String modelInfo;

    @Column(name = "token_usage", columnDefinition = "JSON")
    private String tokenUsage;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
