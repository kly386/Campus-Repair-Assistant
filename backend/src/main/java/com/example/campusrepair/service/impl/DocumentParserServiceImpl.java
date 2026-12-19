package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.dto.ParsedSegment;
import com.example.campusrepair.exception.DocumentParseException;
import com.example.campusrepair.service.DocumentParserService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 文档解析实现。
 *
 * <p>PDF 用 PDFBox 逐页抽取以保留页码；DOCX 用 POI 按标题样式拆分章节；
 * TXT 与异常兜底走 Tika（自带编码探测，GBK 文本也能正确解码）。
 * 扫描件（无文本层）抛 {@link DocumentParseException#CODE_SCANNED}，V1 不做 OCR。
 */
@Slf4j
@Service
public class DocumentParserServiceImpl implements DocumentParserService {

    /** 少于该字符数视为无有效文本（扫描件/空文档） */
    private static final int MIN_TEXT_CHARS = 20;
    /** Tika 单文档文本上限，避免恶意文件占用内存 */
    private static final int TIKA_WRITE_LIMIT = 20 * 1024 * 1024;

    @Override
    public ParsedDocument parse(byte[] content, String originalFilename) {
        if (content == null || content.length == 0) {
            throw new DocumentParseException("文件内容为空");
        }
        String extension = extensionOf(originalFilename);
        ParsedDocument parsed = switch (extension) {
            case "pdf" -> parsePdf(content);
            case "docx" -> parseDocx(content);
            case "txt" -> parseTxt(content);
            default -> throw new DocumentParseException("不支持的文档格式：" + extension);
        };
        if (parsed.isEmpty() || parsed.getCharCount() < MIN_TEXT_CHARS) {
            throw new DocumentParseException(DocumentParseException.CODE_SCANNED,
                    "未提取到有效文本，可能是扫描件或空文档（OCR 将在 V3 支持）");
        }
        log.info("文档解析完成 name={} parser={} pages={} segments={} chars={}",
                originalFilename, parsed.getParser(), parsed.getPageCount(),
                parsed.getSegments().size(), parsed.getCharCount());
        return parsed;
    }

    // ------------------------------------------------------------------ PDF

    private ParsedDocument parsePdf(byte[] content) {
        try (PDDocument document = PDDocument.load(content)) {
            if (document.isEncrypted()) {
                throw new DocumentParseException("PDF 已加密，无法解析");
            }
            ParsedDocument parsed = new ParsedDocument();
            parsed.setPageCount(document.getNumberOfPages());
            parsed.setParser("pdfbox");
            PDFTextStripper stripper = new PDFTextStripper();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = normalize(stripper.getText(document));
                if (!text.isBlank()) {
                    parsed.addSegment(new ParsedSegment(text, page, null));
                }
            }
            if (parsed.isEmpty()) {
                // 兜底：个别 PDF 用 PDFBox 直接抽取为空，但 Tika 能拿到文本（如内嵌表单）
                String tikaText = normalize(extractWithTika(content, "fallback.pdf"));
                if (!tikaText.isBlank()) {
                    parsed.addSegment(new ParsedSegment(tikaText, null, null));
                }
            }
            return parsed;
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw new DocumentParseException("PDF 解析失败：" + e.getMessage(), e);
        }
    }

    // ----------------------------------------------------------------- DOCX

    private ParsedDocument parseDocx(byte[] content) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(content))) {
            ParsedDocument parsed = new ParsedDocument();
            parsed.setParser("poi");
            StringBuilder buffer = new StringBuilder();
            String[] currentSection = {null};
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = normalize(paragraph.getText());
                    if (text.isBlank()) {
                        continue;
                    }
                    if (isHeading(paragraph)) {
                        appendSegment(parsed, buffer, currentSection[0]);
                        currentSection[0] = text;
                        continue;
                    }
                    appendLine(buffer, text);
                } else if (element instanceof XWPFTable table) {
                    for (XWPFTableRow row : table.getRows()) {
                        List<String> cells = new ArrayList<>();
                        row.getTableCells().forEach(cell -> {
                            String cellText = normalize(cell.getText());
                            if (!cellText.isBlank()) {
                                cells.add(cellText.replace('\n', ' '));
                            }
                        });
                        if (!cells.isEmpty()) {
                            appendLine(buffer, String.join(" | ", cells));
                        }
                    }
                }
            }
            appendSegment(parsed, buffer, currentSection[0]);
            if (parsed.isEmpty()) {
                String tikaText = normalize(extractWithTika(content,
                        "fallback.docx"));
                if (!tikaText.isBlank()) {
                    parsed.setParser("tika");
                    parsed.addSegment(new ParsedSegment(tikaText, null, null));
                }
            }
            return parsed;
        } catch (Exception e) {
            // POI 解析异常时退回 Tika，尽量保住文本
            String text;
            try {
                text = normalize(extractWithTika(content, "fallback.docx"));
            } catch (DocumentParseException tikaError) {
                throw tikaError;
            }
            if (text.isBlank()) {
                throw new DocumentParseException("DOCX 解析失败：" + e.getMessage(), e);
            }
            ParsedDocument parsed = new ParsedDocument();
            parsed.setParser("tika");
            parsed.addSegment(new ParsedSegment(text, null, null));
            return parsed;
        }
    }

    private boolean isHeading(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if ((style == null || style.isBlank()) && paragraph.getCTP().getPPr() != null
                && paragraph.getCTP().getPPr().getPStyle() != null) {
            style = paragraph.getCTP().getPPr().getPStyle().getVal();
        }
        if (style == null || style.isBlank()) {
            return false;
        }
        String normalized = style.toLowerCase(Locale.ROOT).replace(" ", "");
        return normalized.startsWith("heading")
                || normalized.startsWith("标题")
                || normalized.matches("h[1-6]")
                || normalized.matches("[1-6]");
    }

    private void appendLine(StringBuilder buffer, String text) {
        if (buffer.length() > 0) {
            buffer.append('\n');
        }
        buffer.append(text);
    }

    private void appendSegment(ParsedDocument parsed, StringBuilder buffer, String sectionTitle) {
        String text = normalize(buffer.toString());
        if (!text.isBlank()) {
            parsed.addSegment(new ParsedSegment(text, null, sectionTitle));
        }
        buffer.setLength(0);
    }

    // ------------------------------------------------------------------ TXT

    private ParsedDocument parseTxt(byte[] content) {
        String text = normalize(extractWithTika(content, "document.txt"));
        if (text.isBlank()) {
            throw new DocumentParseException("文本文件为空");
        }
        ParsedDocument parsed = new ParsedDocument();
        parsed.setParser("tika");
        parsed.addSegment(new ParsedSegment(text, null, null));
        return parsed;
    }

    // ---------------------------------------------------------------- Tika

    private String extractWithTika(byte[] content, String filename) {
        AutoDetectParser parser = new AutoDetectParser();
        BodyContentHandler handler = new BodyContentHandler(TIKA_WRITE_LIMIT);
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        try (InputStream in = new ByteArrayInputStream(content)) {
            parser.parse(in, handler, metadata, new ParseContext());
            return handler.toString();
        } catch (Exception e) {
            throw new DocumentParseException("文档解析失败：" + e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------- helpers

    /**
     * 基础清洗：统一换行、去掉控制字符与页眉页脚常见空白，压缩连续空行。
     * 语义级清洗（分块前）由 ChunkingService 负责。
     */
    private String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        boolean pendingBlank = false;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                pendingBlank = sb.length() > 0;
                continue;
            }
            if (sb.length() > 0) {
                sb.append(pendingBlank ? "\n\n" : "\n");
            }
            sb.append(trimmed);
            pendingBlank = false;
        }
        return sb.toString().strip();
    }

    private String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
