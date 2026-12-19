package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 解析出的文本片段（章节/页级），作为分块前的中间结构。
 *
 * <p>页码仅 PDF 可得，章节标题仅 DOCX（按标题样式）可得，其余为 null。
 */
@Data
public class ParsedSegment {

    /** 片段正文（已做基础清洗，保留段落换行） */
    private String text;

    /** 页码，从 1 开始；不可得时为 null */
    private Integer pageNumber;

    /** 章节标题；不可得时为 null */
    private String sectionTitle;

    public ParsedSegment() {
    }

    public ParsedSegment(String text, Integer pageNumber, String sectionTitle) {
        this.text = text;
        this.pageNumber = pageNumber;
        this.sectionTitle = sectionTitle;
    }
}
