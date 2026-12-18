package com.example.campusrepair.exception;

/**
 * 文档解析失败：格式不支持、文件损坏、加密、扫描件无文本等。
 *
 * <p>调用方据此把 kb_document 置为 FAILED，并把原因写入 kb_ingestion_task.error_message。
 */
public class DocumentParseException extends RuntimeException {

    /** 扫描件（无文本层），V1 不处理，留给 V3 OCR */
    public static final String CODE_SCANNED = "SCANNED";

    private final String code;

    public DocumentParseException(String message) {
        this(null, message, null);
    }

    public DocumentParseException(String code, String message) {
        this(code, message, null);
    }

    public DocumentParseException(String message, Throwable cause) {
        this(null, message, cause);
    }

    public DocumentParseException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean isScanned() {
        return CODE_SCANNED.equals(code);
    }
}
