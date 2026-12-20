package com.example.campusrepair.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "ai_parse_log")
public class AiParseLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "parse_id", nullable = false, length = 64)
    private String parseId;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "raw_request", columnDefinition = "TEXT")
    private String rawRequest;

    @Column(name = "raw_response", columnDefinition = "TEXT")
    private String rawResponse;

    @Column(name = "parsed_result", columnDefinition = "TEXT")
    private String parsedResult;

    @Column(name = "model_version", length = 255)
    private String modelVersion;

    @Column(name = "latency_ms")
    private Integer latencyMs;

    @Column(name = "is_mock", columnDefinition = "TINYINT UNSIGNED")
    private Boolean isMock = false;

    @Column(name = "degraded", columnDefinition = "TINYINT UNSIGNED")
    private Boolean degraded = false;

    @Column(name = "submit_order_id")
    private Long submitOrderId;

    @Column(name = "submit_confirmed", columnDefinition = "TINYINT UNSIGNED")
    private Boolean submitConfirmed;

    @Column(name = "user_edits", columnDefinition = "TEXT")
    private String userEdits;

    @Column(name = "gmt_create", insertable = false, updatable = false)
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified", insertable = false, updatable = false)
    private LocalDateTime gmtModified;
}
