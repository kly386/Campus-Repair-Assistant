package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.dto.ParsedSegment;
import com.example.campusrepair.exception.DocumentParseException;
import com.example.campusrepair.service.DocumentParserService;
import com.example.campusrepair.service.PdfPageOcrService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文档解析实现。
 *
 * <p>PDF 用 PDFBox 逐页抽取以保留页码；DOCX 用 POI 按 Word 结构（样式、outlineLvl、
 * 编号/视觉层级、问答结构）拆分章节；TXT 与异常兜底走 Tika（自带编码探测，GBK 文本也能正确解码）。
 * PDF 页面先抽取文本，无文本页面由本地 Tesseract 按页回退识别。
 */
@Slf4j
@Service
public class DocumentParserServiceImpl implements DocumentParserService {

    /** 少于该字符数视为无有效文本（扫描件/空文档） */
    private static final int MIN_TEXT_CHARS = 20;
    private static final int MIN_PAGE_TEXT_CHARS_BEFORE_OCR = 8;
    /** Tika 单文档文本上限，避免恶意文件占用内存 */
    private static final int TIKA_WRITE_LIMIT = 20 * 1024 * 1024;

    private PdfPageOcrService pdfPageOcrService;

    @Value("${app.ocr.max-pages:100}")
    private int maxOcrPages = 100;

    @Autowired
    public void setPdfPageOcrService(PdfPageOcrService pdfPageOcrService) {
        this.pdfPageOcrService = pdfPageOcrService;
    }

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
            if (parsed.getParser() != null && parsed.getParser().contains("OCR page limit exceeded")) {
                throw new DocumentParseException(DocumentParseException.CODE_SCANNED,
                        "PDF 页数超过 OCR 上限（" + maxOcrPages + "），请拆分文档后重试");
            }
            throw new DocumentParseException(DocumentParseException.CODE_SCANNED,
                    "未提取到有效文本，可能是扫描件或空文档；请确认本地 OCR 已安装并配置中文语言数据");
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
            boolean ocrUsed = false;
            boolean ocrPageLimitExceeded = document.getNumberOfPages() > maxOcrPages;
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = normalize(stripper.getText(document));
                if (text.length() < MIN_PAGE_TEXT_CHARS_BEFORE_OCR && pdfPageOcrService != null
                        && pdfPageOcrService.isAvailable()
                        && !ocrPageLimitExceeded) {
                    String recognized = normalize(pdfPageOcrService.recognize(document, page - 1));
                    if (!recognized.isBlank()) {
                        text = recognized;
                        ocrUsed = true;
                    }
                }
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
            if (ocrUsed) {
                parsed.setParser("pdfbox+tesseract");
            } else if (ocrPageLimitExceeded) {
                parsed.setParser("pdfbox (OCR page limit exceeded)");
            }
            return parsed;
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw new DocumentParseException("PDF 解析失败：" + e.getMessage(), e);
        }
    }

    // ----------------------------------------------------------------- DOCX

    private static final Pattern TEMPLATE_HEADING = Pattern.compile(
            "^(?:实验目的(?:及要求)?|实验内容(?:及要求)?|主要仪器设备(?:与耗材)?"
                    + "|实验主要流程.*|实验原理.*|实验步骤.*|实验结果的分析与评价.*"
                    + "|实验结果分析.*|实验总结|实验心得.*|实验思考.*|注意事项)$");

    private static final Pattern TOC_DOT_LEADER = Pattern.compile(
            "^.*(?:\\.{3,}|…{2,}|·{3,})\\s*\\d{0,4}\\s*$");

    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)^(?:论文题目|论文标题|题目|标题|title)\\s*[:：]?$");

    private static final List<String> COVER_CUES = List.of(
            "实验编号", "实验报告", "学号", "姓名", "指导教师", "指导老师", "实验成绩",
            "实验名称", "学院", "专业班级");

    private static final List<String> MONOSPACE_FONTS = List.of(
            "consolas", "courier new", "courier", "menlo", "monaco", "source code pro",
            "jetbrains mono", "lucida console", "fira code", "cascadia code", "cascadia mono",
            "dejavu sans mono", "liberation mono", "roboto mono", "ubuntu mono", "noto sans mono",
            "noto mono", "ibm plex mono", "anonymous pro", "droid sans mono", "inconsolata",
            "sf mono", "andale mono", "pt mono", "space mono", "hack", "operator mono");

    private static final Pattern CHAPTER_VISUAL = Pattern.compile(
            "^第[一二三四五六七八九十百千零〇两\\d]+章(?:\\s*.*)?$");
    private static final Pattern APPENDIX_VISUAL = Pattern.compile(
            "^附录(?:\\s*[0-9A-Za-z一二三四五六七八九十]{1,3})?(?:\\s*[:：.、．]|\\s+|$).*$");
    private static final Pattern MULTI_NUMBERED_VISUAL = Pattern.compile(
            "^(\\d+(?:\\.\\d+)+)\\.?\\s*(\\S.*)$");
    private static final Pattern SINGLE_NUMBERED_VISUAL = Pattern.compile(
            "^(\\d+)(?:[.、．]\\s*|\\s+)(\\S.*)$");
    private static final Pattern LIST_LIKE = Pattern.compile(
            "^(?:\\d+\\s*[.、．)）]|[一二三四五六七八九十]+\\s*[、.．]"
                    + "|[（(]\\s*[\\d一二三四五六七八九十]+\\s*[)）]|[①-⑳])");
    private static final Pattern CAPTION_LIKE = Pattern.compile(
            "^(?:图|表|附表|附图)\\s*[\\d一二三四五六七八九十A-Za-z]+(?:[.．\\-－]\\d+)*.*");
    private static final Pattern NOTE_LIKE = Pattern.compile(
            "^(?:\\*+\\s*)?注\\s*[:：].*", Pattern.DOTALL);

    private static final Pattern QA_PREFIX = Pattern.compile(
            "^(?:问题\\s*\\d+\\s*[:：]|\\d+\\s*[.、．](?!\\d))");
    private static final Pattern QA_ANSWER_MARKER = Pattern.compile(
            "(?:参考答案|答案\\s*[:：]|答\\s*[:：])");
    private static final Pattern QA_ANSWER_PREFIX = Pattern.compile(
            "^(?:【\\s*参考答案\\s*】|参考答案\\s*[:：]|答案\\s*[:：]|答\\s*[:：])");

    private static final String TERMINATORS = "。！？!?；;";
    private static final String TITLE_FORBIDDEN_PUNCT = "。！？!?；;，,、：:.";

    private static final Pattern STRONG_CODE_START = Pattern.compile(
            "(?:^@[A-Za-z_]\\w*(?:\\([^\\n]*\\))?\\s*$"
                    + "|^package\\s+[\\w.]+\\s*;?\\s*$"
                    + "|^import\\s+(?:static\\s+)?[\\w.*]+\\s*;?\\s*$"
                    + "|^from\\s+[\\w.]+\\s+import\\s+.+$"
                    + "|^(?:public|private|protected)\\s+(?:(?:static|final|abstract|synchronized)\\s+)*"
                    + "(?:class|interface|enum|record|void|[A-Za-z_]\\w*(?:<[^>]+>)?)\\b.*"
                    + "|^(?:static|final|abstract|synchronized)\\s+(?:class|void|interface|enum|record)\\b.*"
                    + "|^(?:class|interface|enum|record)\\s+[A-Za-z_]\\w*\\b.*"
                    + "|^(?:def|function|func|fn)\\s+[\\w$]+\\s*\\(.*\\).*"
                    + "|^(?:const|let|var)\\s+[A-Za-z_$][\\w$]*\\s*=.*"
                    + "|^#\\s*(?:include|define|ifndef|ifdef|pragma|endif)\\b.*"
                    + "|^#!.*"
                    + "|^//.*|^/\\*.*|^\\s*\\*\\s.*|^<!--.*"
                    + "|^</?[A-Za-z][\\w.:-]*(?:\\s+[^>]*)?/?>.*"
                    + "|^[}\\]].*|^\\{\\s*$"
                    + "|^(?i:select\\s+.+\\s+from\\s+.+|insert\\s+into\\s+\\w+.*|update\\s+\\w+\\s+set\\s+.*"
                    + "|delete\\s+from\\s+\\w+.*|create\\s+(?:table|database|index|view)\\s+\\w+.*"
                    + "|alter\\s+table\\s+\\w+.*|drop\\s+(?:table|database|index|view)\\s+\\w+.*)"
                    + "|^semaphore\\s+[A-Za-z_]\\w*\\s*=.*"
                    + "|^(?:mov|inc|dec|add|sub|mul|imul|div|idiv|cmp|test|jmp|je|jne|jz|jnz|jg|jl"
                    + "|jge|jle|ja|jb|call|ret|push|pop|xor|and|or|not|neg|shl|shr|sal|sar|lea"
                    + "|int|nop|hlt|cli|sti|loop|lock|movzx|movsx)\\s+[^\\n]+)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMMENT_CODE_LINE = Pattern.compile(
            "^\\s*(?://.*|/\\*.*|\\*.*|<!--.*|#.*)$");
    private static final Pattern PYTHON_STMT = Pattern.compile(
            "^\\s*(?:(?:if|elif|else|for|while|try|except|finally|with|def|class|async\\s+def)\\b.*:\\s*"
                    + "|(?:import|from|return|yield|pass|break|continue|raise|assert|global|nonlocal)\\b.*)$");
    private static final Pattern CALL_LINE = Pattern.compile(
            "^\\s*(?:(?:if|for|while|switch|catch|synchronized)\\s*\\([^\\n]*\\)\\s*\\{?"
                    + "|[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*\\s*\\([^\\n]*\\)\\s*(?:\\{|;|=>|$).*)$");
    private static final Pattern DECL_LINE = Pattern.compile(
            "^\\s*(?:(?:public|private|protected|static|final|abstract|synchronized|const|let|var)\\s+)*"
                    + "(?:void|int|long|short|byte|char|boolean|float|double|String|var|let|const|function"
                    + "|[A-Z][A-Za-z0-9_<>\\[\\], ?]*)\\s+[A-Za-z_$][\\w$]*\\s*(?:\\(|=|;|\\[|:).*$");
    private static final Pattern ASSIGN_LINE = Pattern.compile(
            "^\\s*(?:[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*|\\[[^\\]]*\\])*"
                    + "|[A-Za-z_$][\\w$]*(?:\\s*,\\s*[A-Za-z_$][\\w$]*)+)"
                    + "\\s*(?:=|-=|\\+=|\\*=|/=|:=)\\s*\\S.*$");
    private static final Pattern SEMICOLON_LINE = Pattern.compile(
            "^\\s*[^\\s。！？；].*;[ \\t]*$");
    private static final Pattern BRACE_LINE = Pattern.compile(
            "^\\s*[}\\]{]\\s*[;)\\]}]*\\s*$");
    private static final Pattern SQL_COLUMN_LINE = Pattern.compile(
            "^\\s*[A-Za-z_]\\w*\\s+(?:INT|INTEGER|BIGINT|SMALLINT|VARCHAR|CHAR|TEXT|DATE|DATETIME"
                    + "|TIMESTAMP|DECIMAL|NUMERIC|FLOAT|DOUBLE|BOOLEAN|BOOL)\\b.*[,;)]?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SQL_CONSTRAINT_LINE = Pattern.compile(
            "^\\s*(?:PRIMARY\\s+KEY|FOREIGN\\s+KEY|UNIQUE|CONSTRAINT|REFERENCES|CHECK|INDEX)\\b.*[,;)]?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern NUMERIC_ENTITY = Pattern.compile(
            "&#(?:[xX]([0-9a-fA-F]+)|(\\d+));?");
    private static final Pattern NAMED_ENTITY = Pattern.compile(
            "&([a-zA-Z][a-zA-Z0-9]+);");

    private ParsedDocument parseDocx(byte[] content) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(content))) {
            ParsedDocument parsed = new ParsedDocument();
            parsed.setParser("poi");
            List<IBodyElement> elements = document.getBodyElements();
            StyleResolver styles = new StyleResolver(document.getStyles());

            int n = elements.size();
            ParaMeta[] metas = new ParaMeta[n];
            double bodyFontSize = computeBodyFontSize(elements);
            for (int i = 0; i < n; i++) {
                IBodyElement element = elements.get(i);
                if (element instanceof XWPFParagraph paragraph) {
                    metas[i] = analyzeParagraph(paragraph, styles);
                }
            }
            for (int i = 0; i < n; i++) {
                if (metas[i] != null && elements.get(i) instanceof XWPFParagraph paragraph) {
                    metas[i].qaQuestion = isQuestionLine(paragraph, metas, elements, i);
                }
            }
            int standaloneTitleIndex = findStandaloneTitleIndex(elements, metas, bodyFontSize);
            if (standaloneTitleIndex >= 0) {
                metas[standaloneTitleIndex].standaloneTitle = true;
                metas[standaloneTitleIndex].text = cleanHeadingText(metas[standaloneTitleIndex].raw);
            }

            int firstStructure = findFirstStructureIndex(elements, metas, standaloneTitleIndex);
            boolean skipCoverPrefix = firstStructure > 0 && looksLikeCoverPrefix(elements, firstStructure)
                    && !(standaloneTitleIndex == 0);
            int titleOffset = standaloneTitleIndex >= 0 ? 1 : 0;
            Map<Integer, Integer> outlineMapping = buildOutlineMapping(elements, metas, titleOffset);

            HeadingStack stack = new HeadingStack();
            StringBuilder codeBuffer = new StringBuilder();
            String codeSection = null;
            Integer codeLevel = null;

            for (int index = 0; index < n; index++) {
                IBodyElement element = elements.get(index);
                if (element instanceof XWPFParagraph paragraph) {
                    ParaMeta meta = metas[index];
                    String raw = meta.raw;
                    if (raw == null || raw.isBlank()) {
                        appendBlankCodeLine(codeBuffer);
                        continue;
                    }
                    if (skipCoverPrefix && index < firstStructure) {
                        continue;
                    }
                    if (meta.noise || meta.placeholder) {
                        continue;
                    }
                    if (meta.blank) {
                        appendBlankCodeLine(codeBuffer);
                        continue;
                    }
                    if (meta.code) {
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

                    String text = meta.text;
                    if (text.isBlank()) {
                        continue;
                    }
                    String headingLabel = cleanHeadingText(raw);
                    if (headingLabel.isBlank()) {
                        continue;
                    }
                    int level = resolveHeadingLevel(paragraph, meta, index, standaloneTitleIndex,
                            outlineMapping, stack, headingLabel, titleOffset);
                    if (level != 0) {
                        boolean qaEntry = meta.qaQuestion;
                        if (level == -1) {
                            // QA 同级兄弟：弹出栈顶同级 QA 后替换
                            level = stack.topIsQa() ? stack.topLevel()
                                    : (stack.isEmpty() ? 1 : stack.deepestLevel() + 1);
                            stack.update(headingLabel, level, true);
                        } else {
                            stack.update(headingLabel, level, qaEntry);
                        }
                        continue;
                    }
                    ParsedSegment segment = new ParsedSegment(
                            text, null, stack.path(), stack.deepestLevel());
                    segment.setBlockType(ParsedSegment.BLOCK_TYPE_TEXT);
                    parsed.addSegment(segment);
                } else if (element instanceof XWPFTable table) {
                    if (skipCoverPrefix && index < firstStructure) {
                        continue;
                    }
                    flushCodeSegment(parsed, codeBuffer, codeSection, codeLevel);
                    codeSection = null;
                    codeLevel = null;
                    appendTableSegment(parsed, table, stack);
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

    private static final class ParaMeta {
        String raw = "";
        String text = "";
        boolean blank;
        boolean noise;
        boolean placeholder;
        boolean code;
        boolean note;
        boolean qaQuestion;
        boolean standaloneTitle;
        int rawHeadingLevel;
    }

    private ParaMeta analyzeParagraph(XWPFParagraph paragraph, StyleResolver styles) {
        ParaMeta meta = new ParaMeta();
        String raw = paragraph.getText();
        meta.raw = raw == null ? "" : raw;
        if (meta.raw.isBlank()) {
            meta.blank = true;
            return meta;
        }
        meta.text = cleanParagraphText(meta.raw);
        if (meta.text.isBlank()) {
            meta.blank = true;
            return meta;
        }
        meta.noise = isNoiseParagraph(meta.raw);
        meta.placeholder = PLACEHOLDER.matcher(meta.text.strip()).matches();
        meta.note = NOTE_LIKE.matcher(meta.text.strip()).matches();
        meta.code = isCodeParagraph(paragraph, meta.raw);
        meta.rawHeadingLevel = styles.resolveLevel(paragraph, meta.raw, meta.note);
        return meta;
    }

    private int resolveHeadingLevel(XWPFParagraph paragraph, ParaMeta meta, int index,
                                    int standaloneTitleIndex, Map<Integer, Integer> outlineMapping,
                                    HeadingStack stack, String headingLabel, int titleOffset) {
        if (index == standaloneTitleIndex) {
            return 1;
        }
        if (meta.rawHeadingLevel > 0 && !meta.note && !meta.placeholder && !meta.code) {
            Integer mapped = outlineMapping.get(meta.rawHeadingLevel);
            if (mapped != null) {
                return mapped;
            }
        }
        if (meta.qaQuestion) {
            return -1;
        }
        if (headingLabel.isBlank()) {
            return 0;
        }
        String text = headingLabel.strip();
        if (text.length() > 90 || endsWithSentencePunctuation(text) || looksLikeCodeLine(text)) {
            return 0;
        }
        if (TEMPLATE_HEADING.matcher(text).matches()) {
            return 1;
        }
        if (meta.note || NOTE_LIKE.matcher(text).matches() || CAPTION_LIKE.matcher(text).matches()) {
            return 0;
        }
        if (isQuestionLike(text) || LIST_LIKE.matcher(text).matches()
                && !SINGLE_NUMBERED_VISUAL.matcher(text).matches()
                && !MULTI_NUMBERED_VISUAL.matcher(text).matches()) {
            return 0;
        }
        if (!isBoldParagraph(paragraph)) {
            return 0;
        }
        if (CHAPTER_VISUAL.matcher(text).matches() || APPENDIX_VISUAL.matcher(text).matches()) {
            if (text.length() <= 60 && !isQuestionLike(text)) {
                return stack.hasTemplateRoot() ? 2 : 1 + titleOffset;
            }
            return 0;
        }
        Matcher multi = MULTI_NUMBERED_VISUAL.matcher(text);
        if (multi.matches() && text.length() <= 90) {
            String number = multi.group(1);
            String rest = multi.group(2).strip();
            if (!rest.isEmpty() && !Character.isDigit(rest.charAt(0))
                    && !isQuestionLike(text) && !CAPTION_LIKE.matcher(text).matches()) {
                return 1 + countChar(number, '.') + titleOffset;
            }
            return 0;
        }
        Matcher single = SINGLE_NUMBERED_VISUAL.matcher(text);
        if (single.matches() && stack.hasTemplateRoot()) {
            String rest = single.group(2).strip();
            if (!rest.isEmpty() && rest.length() <= 60 && !isQuestionLike(text)
                    && !CAPTION_LIKE.matcher(text).matches()) {
                return 2;
            }
        }
        return 0;
    }

    private Map<Integer, Integer> buildOutlineMapping(List<IBodyElement> elements, ParaMeta[] metas,
                                                      int titleOffset) {
        Set<Integer> rawLevels = new LinkedHashSet<>();
        for (int i = 0; i < metas.length; i++) {
            ParaMeta meta = metas[i];
            if (meta == null || meta.blank || meta.noise || meta.placeholder || meta.code || meta.note) {
                continue;
            }
            if (meta.rawHeadingLevel <= 0) {
                continue;
            }
            String label = cleanHeadingText(meta.raw);
            if (label.isBlank() || NOTE_LIKE.matcher(label.strip()).matches()) {
                continue;
            }
            rawLevels.add(meta.rawHeadingLevel);
        }
        List<Integer> sorted = new ArrayList<>(rawLevels);
        sorted.sort(Integer::compareTo);
        Map<Integer, Integer> mapping = new HashMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            mapping.put(sorted.get(i), i + 1 + titleOffset);
        }
        return mapping;
    }

    private boolean looksLikeNoteText(String text) {
        return text != null && NOTE_LIKE.matcher(text.strip()).matches();
    }

    private double computeBodyFontSize(List<IBodyElement> elements) {
        Map<Integer, Integer> weights = new HashMap<>();
        for (IBodyElement element : elements) {
            if (!(element instanceof XWPFParagraph paragraph)) {
                continue;
            }
            String style = paragraph.getStyle();
            if (style != null && style.toLowerCase(Locale.ROOT).startsWith("heading")) {
                continue;
            }
            for (XWPFRun run : paragraph.getRuns()) {
                Double size = run.getFontSizeAsDouble();
                String runText = run.text();
                if (size == null || size <= 0 || runText == null) {
                    continue;
                }
                int weight = runText.replaceAll("\\s+", "").length();
                if (weight == 0) {
                    continue;
                }
                int key = (int) Math.round(size * 2.0);
                weights.merge(key, weight, Integer::sum);
            }
        }
        int bestKey = 22;
        int bestWeight = -1;
        for (Map.Entry<Integer, Integer> entry : weights.entrySet()) {
            if (entry.getValue() > bestWeight) {
                bestWeight = entry.getValue();
                bestKey = entry.getKey();
            }
        }
        return bestKey / 2.0;
    }

    private boolean isStandaloneTitleCandidate(XWPFParagraph paragraph, ParaMeta meta, double bodyFontSize) {
        if (meta.blank || meta.noise || meta.placeholder || meta.code || meta.note) {
            return false;
        }
        if (meta.rawHeadingLevel > 0 || meta.qaQuestion) {
            return false;
        }
        String text = meta.text.replaceAll("\\s+", " ").strip();
        if (text.length() < 2 || text.length() > 60) {
            return false;
        }
        if (TEMPLATE_HEADING.matcher(text).matches() || LIST_LIKE.matcher(text).matches()) {
            return false;
        }
        var pPr = paragraph.getCTP().getPPr();
        if (pPr != null && pPr.getNumPr() != null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (TITLE_FORBIDDEN_PUNCT.indexOf(text.charAt(i)) >= 0) {
                return false;
            }
        }
        boolean emphasized = isBoldParagraph(paragraph)
                || maxFontSize(paragraph) >= bodyFontSize + 2.0 - 0.01;
        return emphasized && text.chars().anyMatch(c -> isCjk((char) c) || Character.isLetter((char) c));
    }

    private int findStandaloneTitleIndex(List<IBodyElement> elements, ParaMeta[] metas,
                                         double bodyFontSize) {
        for (int i = 0; i < elements.size(); i++) {
            IBodyElement element = elements.get(i);
            if (element instanceof XWPFTable table) {
                if (containsCoverCue(table.getText())) {
                    continue;
                }
                return -1;
            }
            if (!(element instanceof XWPFParagraph paragraph)) {
                continue;
            }
            ParaMeta meta = metas[i];
            if (meta == null || meta.blank || meta.noise || meta.placeholder || meta.code) {
                continue;
            }
            String text = meta.text.replaceAll("\\s+", " ").strip();
            if (containsCoverCue(text) || text.matches("^[\\p{IsHan}A-Za-z]{1,10}\\s*[:：]_*\\s*$")) {
                continue;
            }
            if (isStandaloneTitleCandidate(paragraph, meta, bodyFontSize)) {
                return i;
            }
            return -1;
        }
        return -1;
    }

    private int findFirstStructureIndex(List<IBodyElement> elements, ParaMeta[] metas,
                                        int standaloneTitleIndex) {
        if (standaloneTitleIndex >= 0) {
            return standaloneTitleIndex;
        }
        for (int i = 0; i < elements.size(); i++) {
            IBodyElement element = elements.get(i);
            if (element instanceof XWPFTable table) {
                if (containsCoverCue(table.getText())) {
                    continue;
                }
                return i;
            }
            if (!(element instanceof XWPFParagraph paragraph)) {
                continue;
            }
            ParaMeta meta = metas[i];
            if (meta == null || meta.blank || meta.noise || meta.placeholder || meta.code) {
                continue;
            }
            if (meta.rawHeadingLevel > 0 || meta.qaQuestion) {
                return i;
            }
            String label = cleanHeadingText(meta.raw).strip();
            if (TEMPLATE_HEADING.matcher(label).matches()) {
                return i;
            }
            if (isBoldParagraph(paragraph) && (CHAPTER_VISUAL.matcher(label).matches()
                    || APPENDIX_VISUAL.matcher(label).matches()
                    || MULTI_NUMBERED_VISUAL.matcher(label).matches()
                    || SINGLE_NUMBERED_VISUAL.matcher(label).matches())) {
                return i;
            }
        }
        return -1;
    }

    private boolean containsCoverCue(String text) {
        if (text == null) {
            return false;
        }
        for (String cue : COVER_CUES) {
            if (text.contains(cue)) {
                return true;
            }
        }
        return false;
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
        return containsCoverCue(prefix.toString());
    }

    private boolean isQuestionLine(XWPFParagraph paragraph, ParaMeta[] metas,
                                   List<IBodyElement> elements, int index) {
        ParaMeta meta = metas[index];
        if (meta == null || meta.blank || meta.noise || meta.placeholder || meta.code || meta.note) {
            return false;
        }
        String single = meta.text.replaceAll("\\s+", " ").strip();
        if (single.length() > 160 || !QA_PREFIX.matcher(single).find()) {
            return false;
        }
        if (QA_ANSWER_MARKER.matcher(single).find()) {
            return false;
        }
        boolean hasAnswerAfter = false;
        for (int j = index + 1; j < elements.size(); j++) {
            if (elements.get(j) instanceof XWPFTable) {
                break;
            }
            if (!(elements.get(j) instanceof XWPFParagraph)) {
                continue;
            }
            ParaMeta next = metas[j];
            if (next == null || next.blank || next.raw.isBlank()) {
                continue;
            }
            String nextText = next.text.replaceAll("\\s+", " ").strip();
            if (QA_ANSWER_PREFIX.matcher(nextText).find()) {
                hasAnswerAfter = true;
            }
            break;
        }
        if (!hasAnswerAfter) {
            return false;
        }
        if (single.startsWith("问题")) {
            return true;
        }
        boolean hasQuestionMark = single.contains("？") || single.contains("?");
        return hasQuestionMark || isBoldParagraph(paragraph);
    }

    private boolean isQuestionLike(String text) {
        return text != null && (text.contains("？") || text.contains("?"));
    }

    // --------------------------------------------------------- DOCX 样式/结构

    private static final class StyleResolver {
        private final XWPFStyles styles;

        private StyleResolver(XWPFStyles styles) {
            this.styles = styles;
        }

        private int resolveLevel(XWPFParagraph paragraph, String raw, boolean note) {
            var pPr = paragraph.getCTP().getPPr();
            if (pPr != null && pPr.getOutlineLvl() != null
                    && pPr.getOutlineLvl().getVal() != null) {
                int val = pPr.getOutlineLvl().getVal().intValue();
                return val >= 9 ? -1 : val + 1;
            }
            String styleId = paragraph.getStyle();
            if ((styleId == null || styleId.isBlank()) && pPr != null
                    && pPr.getPStyle() != null && pPr.getPStyle().getVal() != null) {
                styleId = pPr.getPStyle().getVal();
            }
            if (styleId == null || styleId.isBlank()) {
                return 0;
            }
            Set<String> visited = new HashSet<>();
            String current = styleId;
            while (current != null && !current.isBlank() && visited.add(current)
                    && visited.size() <= 20) {
                XWPFStyle style = styles == null ? null : styles.getStyle(current);
                if (style == null) {
                    return headingLevelFromName(current);
                }
                var stylePPr = style.getCTStyle() == null ? null : style.getCTStyle().getPPr();
                if (stylePPr != null && stylePPr.getOutlineLvl() != null
                        && stylePPr.getOutlineLvl().getVal() != null) {
                    int val = stylePPr.getOutlineLvl().getVal().intValue();
                    return val >= 9 ? -1 : val + 1;
                }
                int byName = headingLevelFromName(style.getName());
                if (byName > 0) {
                    return byName;
                }
                byName = headingLevelFromName(style.getStyleId());
                if (byName > 0) {
                    return byName;
                }
                String base = style.getBasisStyleID();
                if (base == null || base.isBlank() || base.equals(current)) {
                    break;
                }
                current = base;
            }
            return 0;
        }

        private int headingLevelFromName(String name) {
            if (name == null || name.isBlank()) {
                return 0;
            }
            String normalized = name.strip().toLowerCase(Locale.ROOT)
                    .replaceAll("[\\s_\\-]+", "");
            Matcher matcher = Pattern.compile("^(?:heading|标题|h)([1-9])$").matcher(normalized);
            return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
        }
    }

    private boolean endsWithSentencePunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return TERMINATORS.indexOf(last) >= 0 || last == '，' || last == ','
                || last == '：' || last == ':' || last == '．' || last == '.';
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

    private double maxFontSize(XWPFParagraph paragraph) {
        double max = 0;
        for (XWPFRun run : paragraph.getRuns()) {
            Double size = run.getFontSizeAsDouble();
            if (size != null && size > max && run.text() != null && !run.text().isBlank()) {
                max = size;
            }
        }
        return max;
    }

    // -------------------------------------------------------------- 代码识别

    private boolean isCodeParagraph(XWPFParagraph paragraph, String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return false;
        }
        String text = decodeHtmlEntities(rawText)
                .replace("\r\n", "\n").replace('\r', '\n');
        if (text.isBlank()) {
            return false;
        }
        double monoRatio = monospaceRatio(paragraph);
        if (monoRatio >= 0.75) {
            return isCodeBlockContent(text);
        }
        return looksLikeStrongCodeStart(firstNonBlankLine(text));
    }

    private double monospaceRatio(XWPFParagraph paragraph) {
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
        return total == 0 ? 0 : (double) mono / total;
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

    private boolean looksLikeStrongCodeStart(String line) {
        if (line == null || line.isBlank() || line.length() > 500) {
            return false;
        }
        String text = line.strip();
        if (text.endsWith("。") || text.endsWith("；")) {
            return false;
        }
        return STRONG_CODE_START.matcher(text).matches();
    }

    private boolean looksLikeCodeLine(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String first = firstNonBlankLine(text);
        if (first == null || first.isBlank()) {
            return false;
        }
        return looksLikeStrongCodeStart(first) || lineMatchesCodeStructure(first);
    }

    private boolean isCodeBlockContent(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String cleaned = stripPlainTextHeader(text);
        String[] rawLines = cleaned.split("\\n", -1);
        List<String> lines = new ArrayList<>();
        for (String line : rawLines) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        if (lines.isEmpty()) {
            return false;
        }
        boolean strong = false;
        int codeLines = 0;
        for (String line : lines) {
            if (looksLikeStrongCodeStart(line)) {
                strong = true;
            }
            if (lineMatchesCodeStructure(line)) {
                codeLines++;
            }
        }
        if (strong) {
            return true;
        }
        if (lines.size() == 1) {
            String single = lines.get(0).strip();
            return codeLines == 1 && (single.endsWith(";") || single.endsWith("{")
                    || single.endsWith("}") || single.startsWith("#") || single.startsWith("//"));
        }
        return codeLines >= 2 && codeLines * 10 >= lines.size() * 6;
    }

    private String stripPlainTextHeader(String text) {
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) {
                continue;
            }
            if (lines[i].strip().equalsIgnoreCase("Plain Text")) {
                StringBuilder sb = new StringBuilder();
                for (int j = i + 1; j < lines.length; j++) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(lines[j]);
                }
                return sb.toString();
            }
            break;
        }
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private boolean lineMatchesCodeStructure(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        String stripped = line.strip();
        if (looksLikeStrongCodeStart(stripped)) {
            return true;
        }
        if (ASM_LINE.matcher(stripped).matches()) {
            return true;
        }
        if (COMMENT_CODE_LINE.matcher(line).matches()) {
            return true;
        }
        if (PYTHON_STMT.matcher(line).matches()) {
            return true;
        }
        if (CALL_LINE.matcher(line).matches()) {
            return true;
        }
        if (DECL_LINE.matcher(line).matches()) {
            return true;
        }
        if (ASSIGN_LINE.matcher(line).matches()) {
            return true;
        }
        if (BRACE_LINE.matcher(line).matches()) {
            return true;
        }
        if (SQL_COLUMN_LINE.matcher(stripped).matches()) {
            return true;
        }
        if (SQL_CONSTRAINT_LINE.matcher(stripped).matches()) {
            return true;
        }
        return SEMICOLON_LINE.matcher(line).matches();
    }

    private static final Pattern ASM_LINE = Pattern.compile(
            "^(?i:mov|inc|dec|add|sub|mul|imul|div|idiv|cmp|test|jmp|je|jne|jz|jnz|jg|jl|jge|jle"
                    + "|ja|jb|call|ret|push|pop|xor|and|or|not|neg|shl|shr|sal|sar|lea|int|nop|hlt"
                    + "|cli|sti|loop|lock|movzx|movsx)\\s+(?:[a-zA-Z]{2,5}|\\[[^\\]]+\\]|\\d+"
                    + "|0x[0-9a-fA-F]+)\\b.*$");

    private String firstNonBlankLine(String text) {
        if (text == null) {
            return null;
        }
        for (String line : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            if (!line.isBlank()) {
                return line.strip();
            }
        }
        return null;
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

    // -------------------------------------------------------------- 表格提取

    private void appendTableSegment(ParsedDocument parsed, XWPFTable table, HeadingStack stack) {
        List<XWPFTableRow> rows = table.getRows();
        if (rows.size() == 1 && rows.get(0).getTableCells().size() == 1) {
            String cellText = extractCellText(rows.get(0).getCell(0));
            if (isCodeBlockContent(cellText)) {
                String code = cleanCodeParagraph(stripPlainTextHeader(cellText));
                if (!code.isBlank()) {
                    ParsedSegment segment = new ParsedSegment(
                            code, null, stack.path(), stack.deepestLevel());
                    segment.setBlockType(ParsedSegment.BLOCK_TYPE_CODE);
                    parsed.addSegment(segment);
                    return;
                }
            }
        }
        String tableText = buildTableText(table);
        if (!tableText.isBlank()) {
            ParsedSegment segment = new ParsedSegment(
                    tableText, null, stack.path(), stack.deepestLevel());
            segment.setBlockType(ParsedSegment.BLOCK_TYPE_TABLE);
            parsed.addSegment(segment);
        }
    }

    private String buildTableText(XWPFTable table) {
        StringBuilder tableText = new StringBuilder();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                String cellText = extractCellText(cell)
                        .replace('\u00A0', ' ')
                        .replace('\u3000', ' ')
                        .replaceAll("\\s+", " ")
                        .strip();
                cells.add(cellText);
            }
            while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) {
                cells.remove(cells.size() - 1);
            }
            if (cells.isEmpty()) {
                continue;
            }
            if (tableText.length() > 0) {
                tableText.append('\n');
            }
            tableText.append(String.join(" | ", cells));
        }
        return tableText.toString();
    }

    /** 逐段落拼接单元格文本，保留段落间换行与段落内 w:br 换行，避免 getText() 丢失换行。 */
    private String extractCellText(XWPFTableCell cell) {
        StringBuilder sb = new StringBuilder();
        for (XWPFParagraph paragraph : cell.getParagraphs()) {
            String text = decodeHtmlEntities(paragraph.getText());
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(text == null ? "" : text);
        }
        return sb.toString();
    }

    // -------------------------------------------------------------- 文本清洗

    private String cleanParagraphText(String raw) {
        return normalize(raw);
    }

    private String cleanHeadingText(String raw) {
        String text = normalize(raw).replaceAll("\\s+", " ").strip();
        return text.replaceAll("[（(][^（）()]*(?:另加|不够填写|附页)[^（）()]*[)）]\\s*$", "").strip();
    }

    /** 代码段落保留前导缩进与内部换行，只清理行尾空白与控制字符。 */
    private String cleanCodeParagraph(String raw) {
        String text = decodeHtmlEntities(raw)
                .replace("\r\n", "\n").replace('\r', '\n')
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
        return String.join("\n", Arrays.copyOfRange(lines, start, end));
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
        // 表单式占位行：如“Gitee网址：__________”“姓名：____”，没有正文检索价值。
        if (text.matches("^[^：:\\n]{1,30}[:：]\\s*[_＿—\\-]{4,}\\s*$")
                || text.matches("^[_＿—\\-]{6,}$")) {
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

    // ------------------------------------------------------------ 实体解码

    private String decodeHtmlEntities(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('&') < 0) {
            return raw == null ? "" : raw;
        }
        Matcher numeric = NUMERIC_ENTITY.matcher(raw);
        StringBuilder sb = new StringBuilder(raw.length());
        while (numeric.find()) {
            int codePoint = -1;
            try {
                if (numeric.group(1) != null) {
                    codePoint = Integer.parseInt(numeric.group(1), 16);
                } else if (numeric.group(2) != null) {
                    codePoint = Integer.parseInt(numeric.group(2));
                }
            } catch (NumberFormatException ignored) {
                // 非法数字实体保持原样
            }
            String replacement = numeric.group();
            boolean validCodePoint = codePoint > 0 && codePoint <= 0x10FFFF
                    && !(codePoint >= 0xD800 && codePoint <= 0xDFFF);
            if (validCodePoint) {
                try {
                    replacement = new String(Character.toChars(codePoint));
                } catch (IllegalArgumentException ignored) {
                    // 保持原样
                }
            }
            numeric.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        numeric.appendTail(sb);
        String step = sb.toString();
        if (step.indexOf('&') < 0) {
            return step;
        }
        Matcher named = NAMED_ENTITY.matcher(step);
        StringBuilder out = new StringBuilder(step.length());
        while (named.find()) {
            String replacement = decodeNamedEntity(named.group(1).toLowerCase(Locale.ROOT));
            named.appendReplacement(out, Matcher.quoteReplacement(
                    replacement != null ? replacement : named.group()));
        }
        named.appendTail(out);
        return out.toString();
    }

    private String decodeNamedEntity(String name) {
        return switch (name) {
            case "nbsp" -> " ";
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            case "mdash" -> "\u2014";
            case "ndash" -> "\u2013";
            case "hellip" -> "\u2026";
            case "ldquo" -> "\u201C";
            case "rdquo" -> "\u201D";
            case "lsquo" -> "\u2018";
            case "rsquo" -> "\u2019";
            case "laquo" -> "\u00AB";
            case "raquo" -> "\u00BB";
            case "middot" -> "\u00B7";
            case "bull" -> "\u2022";
            case "times" -> "\u00D7";
            case "divide" -> "\u00F7";
            case "plusmn" -> "\u00B1";
            case "deg" -> "\u00B0";
            case "copy" -> "\u00A9";
            case "reg" -> "\u00AE";
            case "trade" -> "\u2122";
            case "ensp", "emsp", "thinsp" -> " ";
            case "zwnj", "zwj", "shy" -> "";
            case "sup2" -> "\u00B2";
            case "sup3" -> "\u00B3";
            case "frac12" -> "\u00BD";
            case "frac14" -> "\u00BC";
            case "frac34" -> "\u00BE";
            case "le" -> "\u2264";
            case "ge" -> "\u2265";
            case "ne" -> "\u2260";
            case "asymp" -> "\u2248";
            case "infin" -> "\u221E";
            case "radic" -> "\u221A";
            case "sum" -> "\u2211";
            case "prod" -> "\u220F";
            case "rarr" -> "\u2192";
            case "larr" -> "\u2190";
            case "uarr" -> "\u2191";
            case "darr" -> "\u2193";
            case "harr" -> "\u2194";
            case "alpha" -> "\u03B1";
            case "beta" -> "\u03B2";
            case "gamma" -> "\u03B3";
            case "delta" -> "\u03B4";
            case "pi" -> "\u03C0";
            case "sigma" -> "\u03C3";
            case "mu" -> "\u03BC";
            case "lambda" -> "\u03BB";
            case "theta" -> "\u03B8";
            case "omega" -> "\u03C9";
            default -> null;
        };
    }

    // ------------------------------------------------------------ 标题栈

    private static final class HeadingStack {
        private final List<HeadingEntry> entries = new ArrayList<>();

        private void update(String title, int level) {
            update(title, level, false);
        }

        private void update(String title, int level, boolean qa) {
            int safeLevel = Math.max(1, level);
            while (!entries.isEmpty() && entries.get(entries.size() - 1).level >= safeLevel) {
                entries.remove(entries.size() - 1);
            }
            entries.add(new HeadingEntry(title.strip(), safeLevel, qa));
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

        private boolean topIsQa() {
            return !entries.isEmpty() && entries.get(entries.size() - 1).qa;
        }

        private int topLevel() {
            return entries.get(entries.size() - 1).level;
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
        private final boolean qa;

        private HeadingEntry(String title, int level, boolean qa) {
            this.title = title;
            this.level = level;
            this.qa = qa;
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
     * 基础清洗：统一换行、解码常见 HTML 实体、去掉控制字符与页眉页脚常见空白，压缩连续空行。
     * 语义级清洗（分块前）由 ChunkingService 负责。
     */
    private String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = decodeHtmlEntities(raw)
                .replace("\r\n", "\n").replace('\r', '\n')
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
