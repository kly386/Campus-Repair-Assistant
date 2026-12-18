package com.example.campusrepair.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档解析结果：按页/章节切好的文本片段，交给分块服务处理。
 */
@Data
public class ParsedDocument {

    private List<ParsedSegment> segments = new ArrayList<>();

    /** PDF 页数；其他格式为 0 */
    private int pageCount;

    /** 解析出的总字符数（去空白后统计） */
    private int charCount;

    /** 实际使用的解析器：pdfbox / poi / tika */
    private String parser;

    public void addSegment(ParsedSegment segment) {
        if (segment == null || segment.getText() == null || segment.getText().isBlank()) {
            return;
        }
        segments.add(segment);
        charCount += segment.getText().replaceAll("\\s+", "").length();
    }

    public boolean isEmpty() {
        return charCount == 0;
    }

    /** 拼接全文，便于日志与兜底 */
    public String fullText() {
        StringBuilder sb = new StringBuilder();
        for (ParsedSegment segment : segments) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(segment.getText());
        }
        return sb.toString();
    }
}
