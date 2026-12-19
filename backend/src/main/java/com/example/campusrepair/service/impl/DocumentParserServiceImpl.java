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
import org.apache.poi.xwpf.usermodel.XWPFRun;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
            // 按阅读顺序输出，并保留 PDF 的换行，避免标题和正文被拼成一行。
            stripper.setSortByPosition(true);
            stripper.setLineSeparator("\n");
            stripper.setSuppressDuplicateOverlappingText(true);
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

    private static final Pattern MANUAL_NUMBERED_HEADING = Pattern.compile(
            "^(\\d+(?:\\.\\d+)*)(?:\\.\\s+|、\\s*|\\s+)(\\S.*)$");

    /** 实验报告模板中常见的一级栏目（常为普通样式、非加粗） */
    private static final Pattern TEMPLATE_HEADING = Pattern.compile(
            "^(?:实验目的(?:及要求)?|实验内容(?:及要求)?|主要仪器设备(?:与耗材)?"
                    + "|实验主要流程.*|实验原理.*|实验步骤.*|实验结果的分析与评价.*"
                    + "|实验结果分析.*|实验总结|实验心得.*|实验思考.*|注意事项)$");

    private static final Pattern TOC_DOT_LEADER = Pattern.compile(
            "^.*(?:\\.{3,}|…{2,}|·{3,})\\s*\\d{0,4}\\s*$");

    private static final List<String> COVER_CUES = List.of(
            "实验编号", "实验报告", "学号", "姓名", "指导教师", "实验成绩", "实验名称", "学院");

    private static final List<String> MONOSPACE_FONTS = List.of(
            "consolas", "courier new", "courier", "menlo", "monaco", "source code pro",
            "jetbrains mono", "lucida console", "fira code", "cascadia code");

    private static final String TERMINATORS = "。！？!?；;";

    private ParsedDocument parseDocx(byte[] content) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(content))) {
            ParsedDocument parsed = new ParsedDocument();
            parsed.setParser("poi");
            List<IBodyElement> elements = document.getBodyElements();

            int firstHeading = findFirstHeadingIndex(elements);
            boolean skipCoverPrefix = firstHeading > 0 && looksLikeCoverPrefix(elements, firstHeading);

            HeadingStack stack = new HeadingStack();
            StringBuilder codeBuffer = new StringBuilder();
            String codeSection = null;
            Integer codeLevel = null;

            for (int index = 0; index < elements.size(); index++) {
                IBodyElement element = elements.get(index);
                if (element instanceof XWPFParagraph paragraph) {
                    String raw = paragraph.getText();
                    if (raw == null || raw.isBlank()) {
                        appendBlankCodeLine(codeBuffer);
                        continue;
                    }
                    if (skipCoverPrefix && index < firstHeading) {
                        continue;
                    }
                    if (isNoiseParagraph(raw)) {
                        continue;
                    }
                    if (isCodeParagraph(paragraph, raw)) {
                        if (codeBuffer.length() == 0) {
                            codeSection = stack.path();
                            codeLevel = stack.deepestLevel();
                        }
                        appendCodeParagraph(codeBuffer, raw);
                        continue;
                    }
                    flushCodeSegment(parsed, codeBuffer, codeSection, codeLevel);
                    codeSection = null;
                    codeLevel = null;

                    String text = cleanParagraphText(raw);
                    if (text.isBlank()) {
                        continue;
                    }
                    String headingLabel = cleanHeadingText(text);
                    int level = manualHeadingLevel(paragraph, headingLabel, stack);
                    if (level > 0) {
                        stack.update(headingLabel, level);
                        continue;
                    }
                    ParsedSegment segment = new ParsedSegment(
                            text, null, stack.path(), stack.deepestLevel());
                    segment.setBlockType(ParsedSegment.BLOCK_TYPE_TEXT);
                    parsed.addSegment(segment);
                } else if (element instanceof XWPFTable table) {
                    if (skipCoverPrefix && index < firstHeading) {
                        continue;
                    }
                    flushCodeSegment(parsed, codeBuffer, codeSection, codeLevel);
                    codeSection = null;
                    codeLevel = null;

                    StringBuilder tableText = new StringBuilder();
                    for (XWPFTableRow row : table.getRows()) {
                        List<String> cells = new ArrayList<>();
                        row.getTableCells().forEach(cell -> {
                            String cellText = normalize(cell.getText()).replace('\n', ' ').strip();
                            if (!cellText.isBlank()) {
                                cells.add(cellText);
                            }
                        });
                        if (!cells.isEmpty()) {
                            if (tableText.length() > 0) {
                                tableText.append('\n');
                            }
                            tableText.append(String.join(" | ", cells));
                        }
                    }
                    if (tableText.length() > 0) {
                        ParsedSegment segment = new ParsedSegment(
                                tableText.toString(), null, stack.path(), stack.deepestLevel());
                        segment.setBlockType(ParsedSegment.BLOCK_TYPE_TABLE);
                        parsed.addSegment(segment);
                    }
                }
            }
            flushCodeSegment(parsed, codeBuffer, codeSection, codeLevel);

            if (parsed.isEmpty()) {
                String tikaText = normalize(extractWithTika(content, "fallback.docx"));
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

    private int findFirstHeadingIndex(List<IBodyElement> elements) {
        HeadingStack emptyStack = new HeadingStack();
        for (int i = 0; i < elements.size(); i++) {
            if (!(elements.get(i) instanceof XWPFParagraph paragraph)) {
                continue;
            }
            String raw = paragraph.getText();
            if (raw == null || raw.isBlank() || isCodeParagraph(paragraph, raw)) {
                continue;
            }
            String text = cleanParagraphText(raw);
            if (text.isBlank()) {
                continue;
            }
            String label = cleanHeadingText(text);
            if (manualHeadingLevel(paragraph, label, emptyStack) > 0) {
                return i;
            }
        }
        return -1;
    }

    private boolean looksLikeCoverPrefix(List<IBodyElement> elements, int endExclusive) {
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < endExclusive && i < elements.size(); i++) {
            if (elements.get(i) instanceof XWPFParagraph paragraph) {
                prefix.append(paragraph.getText()).append('\n');
            } else if (elements.get(i) instanceof XWPFTable table) {
                prefix.append(table.getText()).append('\n');
            }
        }
        String text = prefix.toString();
        for (String cue : COVER_CUES) {
            if (text.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    /** 返回标题层级；0 表示普通正文。支持 Heading1 / 标题 1 / h1 / 1 等样式，并补充无样式实验报告识别。 */
    private int headingLevel(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if ((style == null || style.isBlank()) && paragraph.getCTP().getPPr() != null
                && paragraph.getCTP().getPPr().getPStyle() != null) {
            style = paragraph.getCTP().getPPr().getPStyle().getVal();
        }
        if (style == null || style.isBlank()) {
            return 0;
        }
        String normalized = style.toLowerCase(Locale.ROOT).replace(" ", "");
        if (normalized.matches("h[1-6]") || normalized.matches("[1-6]")) {
            return Integer.parseInt(normalized.replace("h", ""));
        }
        if (normalized.startsWith("heading") || normalized.startsWith("标题")) {
            for (int i = 0; i < normalized.length(); i++) {
                char c = normalized.charAt(i);
                if (c >= '1' && c <= '6') {
                    return c - '0';
                }
            }
            return 1;
        }
        return 0;
    }

    /**
     * 手动标题识别：模板栏目（实验目的/实验内容/...）与非样式加粗编号标题（1. / 2.1 ...）
     * 在 Word 中常全部使用 Normal 样式，必须通过文字格式和模式补足章节边界。
     */
    private int manualHeadingLevel(XWPFParagraph paragraph, String headingLabel, HeadingStack stack) {
        if (headingLabel == null || headingLabel.isBlank()) {
            return 0;
        }
        int styleLevel = headingLevel(paragraph);
        if (styleLevel > 0) {
            return styleLevel;
        }
        String text = headingLabel.strip();
        if (text.length() > 90 || endsWithSentencePunctuation(text) || looksLikeCodeLine(text)) {
            return 0;
        }
        if (TEMPLATE_HEADING.matcher(text).matches()) {
            return 1;
        }
        if (!isBoldParagraph(paragraph)) {
            return 0;
        }
        Matcher numbered = MANUAL_NUMBERED_HEADING.matcher(text);
        if (numbered.matches() && !numbered.group(2).isBlank()) {
            int level = 1 + countChar(numbered.group(1), '.');
            // 实验报告模板栏（如“实验主要流程”）是顶层章节，其内编号标题作为子章节保留完整路径
            return stack.hasTemplateRoot() ? level + 1 : level;
        }
        if (isUnnumberedBoldHeading(text)) {
            return stack.isEmpty() ? 1 : Math.min(6, stack.deepestLevel() + 1);
        }
        return 0;
    }

    private boolean isUnnumberedBoldHeading(String text) {
        if (text.length() > 50) {
            return false;
        }
        if (text.matches("^[图表]\\s*\\d.*") || text.matches("^注[:：].*")) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (TERMINATORS.indexOf(c) >= 0 || c == '，' || c == ',' || c == '：' || c == ':') {
                return false;
            }
        }
        return text.chars().anyMatch(c -> isCjk((char) c) || Character.isLetter((char) c));
    }

    private boolean isBoldParagraph(XWPFParagraph paragraph) {
        int total = 0;
        int bold = 0;
        for (XWPFRun run : paragraph.getRuns()) {
            String runText = run.text();
            if (runText == null) {
                continue;
            }
            int weight = runText.replaceAll("\\s+", "").length();
            if (weight == 0) {
                continue;
            }
            total += weight;
            if (run.isBold()) {
                bold += weight;
            }
        }
        return total > 0 && bold * 10 >= total * 7;
    }

    private boolean isCodeParagraph(XWPFParagraph paragraph, String rawText) {
        int total = 0;
        int mono = 0;
        for (XWPFRun run : paragraph.getRuns()) {
            String runText = run.text();
            if (runText == null || runText.isBlank()) {
                continue;
            }
            int weight = runText.replaceAll("\\s+", "").length();
            if (weight == 0) {
                continue;
            }
            total += weight;
            if (isMonospaceFont(fontFamilyOf(run))) {
                mono += weight;
            }
        }
        if (total > 0 && mono * 10 >= total * 6) {
            return true;
        }
        return looksLikeCodeLine(rawText.strip());
    }

    private String fontFamilyOf(XWPFRun run) {
        String family = run.getFontFamily();
        if (family != null && !family.isBlank()) {
            return family;
        }
        try {
            var rPr = run.getCTR().getRPr();
            if (rPr != null && !rPr.getRFontsList().isEmpty()) {
                for (var fonts : rPr.getRFontsList()) {
                    for (String candidate : new String[]{fonts.getAscii(), fonts.getHAnsi(),
                            fonts.getEastAsia(), fonts.getCs()}) {
                        if (candidate != null && !candidate.isBlank()) {
                            return candidate;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 字体信息缺失时按普通正文处理
        }
        return null;
    }

    private boolean isMonospaceFont(String family) {
        if (family == null || family.isBlank()) {
            return false;
        }
        String normalized = family.toLowerCase(Locale.ROOT);
        for (String font : MONOSPACE_FONTS) {
            if (normalized.contains(font)) {
                return true;
            }
        }
        return false;
    }

    /** 无等宽字体时的保守代码特征判断，避免把普通中文说明误判为代码。 */
    private boolean looksLikeCodeLine(String text) {
        if (text == null || text.isBlank() || text.length() > 400) {
            return false;
        }
        if (text.endsWith("。") || text.endsWith("；")) {
            return false;
        }
        String firstLine = text.split("\\n", 2)[0].strip();
        if (firstLine.matches("^(?:@\\w+.*|package\\s+.*|import\\s+.*|public\\s+.*|private\\s+.*"
                + "|protected\\s+.*|class\\s+.*|interface\\s+.*|enum\\s+.*|//.*|/\\*.*|\\*.*"
                + "|</?[A-Za-z][\\w.:-]*(?:\\s+[^>]*)?>|\\}|\\{).*")) {
            return true;
        }
        return (text.contains("{") && text.contains("}"))
                || (text.contains(";") && text.chars().noneMatch(c -> c == '。'));
    }

    private void appendCodeParagraph(StringBuilder codeBuffer, String rawText) {
        String code = cleanCodeParagraph(rawText);
        if (code.isBlank()) {
            return;
        }
        if (codeBuffer.length() > 0 && codeBuffer.charAt(codeBuffer.length() - 1) != '\n') {
            codeBuffer.append('\n');
        }
        codeBuffer.append(code);
    }

    private void appendBlankCodeLine(StringBuilder codeBuffer) {
        if (codeBuffer.length() == 0) {
            return;
        }
        if (codeBuffer.charAt(codeBuffer.length() - 1) != '\n') {
            codeBuffer.append('\n');
        }
        if (!codeBuffer.toString().endsWith("\n\n")) {
            codeBuffer.append('\n');
        }
    }

    private void flushCodeSegment(ParsedDocument parsed, StringBuilder buffer,
                                  String sectionTitle, Integer sectionLevel) {
        if (buffer.length() == 0) {
            return;
        }
        String code = trimBlankLines(buffer.toString());
        buffer.setLength(0);
        if (code.isBlank()) {
            return;
        }
        ParsedSegment segment = new ParsedSegment(code, null, sectionTitle, sectionLevel);
        segment.setBlockType(ParsedSegment.BLOCK_TYPE_CODE);
        parsed.addSegment(segment);
    }

    private String cleanParagraphText(String raw) {
        return normalize(raw);
    }

    private String cleanHeadingText(String raw) {
        String text = normalize(raw).replaceAll("\\s+", " ").strip();
        return text.replaceAll("[（(][^（）()]*(?:另加|不够填写|附页)[^（）()]*[)）]\\s*$", "").strip();
    }

    /** 代码段落保留前导缩进与内部换行，只清理行尾空白与控制字符。 */
    private String cleanCodeParagraph(String raw) {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        for (String line : lines) {
            String trimmed = line.replaceAll("[\\t ]+$", "");
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(trimmed);
        }
        return trimBlankLines(sb.toString());
    }

    private String trimBlankLines(String text) {
        String[] lines = text.split("\n", -1);
        int start = 0;
        int end = lines.length;
        while (start < end && lines[start].isBlank()) {
            start++;
        }
        while (end > start && lines[end - 1].isBlank()) {
            end--;
        }
        if (start >= end) {
            return "";
        }
        return String.join("\n", java.util.Arrays.copyOfRange(lines, start, end));
    }

    private boolean isNoiseParagraph(String raw) {
        String text = cleanParagraphText(raw).strip();
        if (text.isEmpty()) {
            return false;
        }
        if (text.matches("(?i)^(?:目\\s*录|contents?)$")) {
            return true;
        }
        if (text.matches("^(?:修订记录|版本记录|修订历史|变更记录|文档修订)$")) {
            return true;
        }
        if (text.matches("^注[:：]\\s*实验成绩等级.*") || text.startsWith("实验成绩等级分为")) {
            return true;
        }
        String[] lines = text.split("\\n");
        int nonBlank = 0;
        int tocLines = 0;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            nonBlank++;
            if (TOC_DOT_LEADER.matcher(trimmed).matches()) {
                tocLines++;
            }
        }
        return nonBlank > 0 && tocLines == nonBlank;
    }

    private boolean endsWithSentencePunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return TERMINATORS.indexOf(last) >= 0 || last == '，' || last == ',' || last == '：'
                || last == ':' || last == '。';
    }

    private boolean isCjk(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF')
                || (c >= '\u3400' && c <= '\u4DBF')
                || (c >= '\uF900' && c <= '\uFAFF');
    }

    private int countChar(String text, char target) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }

    private static final class HeadingStack {
        private final List<HeadingEntry> entries = new ArrayList<>();

        private void update(String title, int level) {
            int safeLevel = Math.max(1, level);
            while (entries.size() >= safeLevel) {
                entries.remove(entries.size() - 1);
            }
            entries.add(new HeadingEntry(title, safeLevel));
        }

        private String path() {
            if (entries.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (HeadingEntry entry : entries) {
                if (sb.length() > 0) {
                    sb.append(" > ");
                }
                sb.append(entry.title);
            }
            String path = sb.toString();
            return path.length() <= 255 ? path : path.substring(0, 255);
        }

        private Integer deepestLevel() {
            return entries.isEmpty() ? null : entries.get(entries.size() - 1).level;
        }

        private boolean isEmpty() {
            return entries.isEmpty();
        }

        private boolean hasTemplateRoot() {
            if (entries.isEmpty()) {
                return false;
            }
            HeadingEntry root = entries.get(0);
            return root.level == 1 && TEMPLATE_HEADING.matcher(root.title).matches();
        }
    }

    private static final class HeadingEntry {
        private final String title;
        private final int level;

        private HeadingEntry(String title, int level) {
            this.title = title;
            this.level = level;
        }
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
