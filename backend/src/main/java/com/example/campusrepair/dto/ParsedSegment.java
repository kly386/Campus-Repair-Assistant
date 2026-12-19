package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 解析出的文本片段（章节/页级），作为分块前的中间结构。
 *
 * <p>PDF 按页输出，pageNumber 有值；DOCX 按结构输出，每个正文段落/代码块/表格
 * 作为一个片段，blockType 区分内容类型，sectionTitle 保存完整章节路径。
 * 页码仅 PDF 可得，其他格式为 null。
 */
@Data
public class ParsedSegment {

    public static final String BLOCK_TYPE_TEXT = "text";
    public static final String BLOCK_TYPE_CODE = "code";
    public static final String BLOCK_TYPE_TABLE = "table";

    /** 片段正文（已做基础清洗，保留段落/代码换行） */
    private String text;

    /** 页码，从 1 开始；不可得时为 null */
    private Integer pageNumber;

    /** 章节标题/完整章节路径；不可得时为 null */
    private String sectionTitle;

    /** 章节层级（1=一级标题，2=二级标题）；不可得时为 null */
    private Integer sectionLevel;

    /**
     * 内容类型：text / code / table；PDF 与纯文本片段为 null（交给分块器按行识别）。
     */
    private String blockType;

    public ParsedSegment() {
    }

    public ParsedSegment(String text, Integer pageNumber, String sectionTitle) {
        this(text, pageNumber, sectionTitle, null);
    }

    public ParsedSegment(String text, Integer pageNumber, String sectionTitle, Integer sectionLevel) {
        this.text = text;
        this.pageNumber = pageNumber;
        this.sectionTitle = sectionTitle;
        this.sectionLevel = sectionLevel;
    }

    public ParsedSegment(String text, Integer pageNumber, String sectionTitle,
                         Integer sectionLevel, String blockType) {
        this(text, pageNumber, sectionTitle, sectionLevel);
        this.blockType = blockType;
    }
}
