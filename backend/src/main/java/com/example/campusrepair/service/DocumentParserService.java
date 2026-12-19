package com.example.campusrepair.service;

import com.example.campusrepair.dto.ParsedDocument;

/**
 * 文档解析（V1：PDF / DOCX / TXT）。
 *
 * <p>只负责把字节流解析成带页码/章节的文本片段，不做清洗分块、不落库。
 * 扫描 PDF 在无法提取文本的页面尝试本地 OCR；损坏文件、加密文件抛
 * {@link com.example.campusrepair.exception.DocumentParseException}。
 */
public interface DocumentParserService {

    /**
     * 解析文档。
     *
     * @param content          原始文件字节
     * @param originalFilename 原始文件名，用于判断扩展名与格式提示
     * @return 按页/章节切分的文本片段
     */
    ParsedDocument parse(byte[] content, String originalFilename);
}
