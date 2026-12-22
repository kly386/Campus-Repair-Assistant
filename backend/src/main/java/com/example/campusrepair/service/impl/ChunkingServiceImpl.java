package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.ChunkDraft;
import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.dto.ParsedSegment;
import com.example.campusrepair.service.ChunkingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构感知分块实现。
 *
 * <p>处理顺序：去页眉页脚/页码 → 过滤封面、修订记录、目录 → 识别章节层级 →
 * 按章节聚合文本/代码/表格块 → 文本按完整段落与句子切分，代码按完整方法/逻辑块切分并保留缩进，
 * 仅在长文本同一段落内部按句边界保留小段语义重叠。
 *
 * <p>与旧版按页切分不同，本实现会把跨页的同一章节合并后再切分，目录页和封面不会进入向量库。
 * DOCX 解析器会输出带 blockType 与完整章节路径的块，章节标题绑定到每个 Chunk 的 sectionTitle；
 * PDF/Tika 仍按行识别标题与表格。表格行、图题/表题会保持完整结构。
 *
 * <p>默认目标 600 字符、上限 800、重叠 60，可通过 app.kb.chunk.* 调整；代码块/表格可适度突破目标长度。
 * 中文按字、英文按词估算 token，仅用于展示与排序，不参与精确计费。
 */
@Slf4j
@Service
public class ChunkingServiceImpl implements ChunkingService {

    /** 纯页码行：3 / - 3 - / 第 3 页 / 第 3 页 共 26 页 / Page 3 of 10 */
    private static final Pattern PAGE_NUMBER_LINE = Pattern.compile(
            "^(?:[-—\\s]*\\d+[-—\\s]*"
                    + "|第\\s*\\d+\\s*页(?:\\s*[/／]?\\s*共\\s*\\d+\\s*页)?"
                    + "|page\\s+\\d+(?:\\s+of\\s+\\d+)?)$",
            Pattern.CASE_INSENSITIVE);

    /** 目录行：标题后跟点线/省略号/长空白，再接页码 */
    private static final Pattern TOC_LINE = Pattern.compile(
            "^.*(?:\\.{3,}|…{2,}|·{3,}|\\s{4,})\\s*\\d{1,4}\\s*$");

    private static final Pattern TOC_TITLE = Pattern.compile(
            "^\\s*(?:目\\s*录|contents?)\\s*$", Pattern.CASE_INSENSITIVE);

    /** 第 3 章 / 第三章 / 第 3 节 */
    private static final Pattern CHAPTER_HEADING = Pattern.compile(
            "^第\\s*[一二三四五六七八九十百零〇0-9]+\\s*[章节篇部分]\\s*\\S.*$");

    /** 3 静态设计 / 3.1 系统总体架构 / 1. AOP 概念与工程准备 */
    private static final Pattern NUMBERED_HEADING = Pattern.compile(
            "^(\\d+(?:\\.\\d+)*)(?:\\.\\s+|、\\s*|\\s+)(\\S.*)$");

    /** 一、总体要求 */
    private static final Pattern CN_NUMBERED_HEADING = Pattern.compile(
            "^[一二三四五六七八九十]+[、.．]\\s*\\S.*$");

    /** 附录 A 源码目录结构 */
    private static final Pattern APPENDIX_HEADING = Pattern.compile(
            "^附\\s*录\\s*[A-Za-z一二三四五六七八九十0-9]*\\s*\\S.*$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TABLE_CAPTION = Pattern.compile(
            "^表\\s*\\d+(?:[.\\-]\\d+)*\\s*.*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern FIGURE_CAPTION = Pattern.compile(
            "^图\\s*\\d+(?:[.\\-]\\d+)*\\s*.*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern TABLE_ROW = Pattern.compile("^.*\\s\\|\\s.*$");

    private static final String TERMINATORS = "。！？!?；;";

    private static final int MIN_OVERLAP = 20;
    private static final int MAX_SECTION_TITLE_LENGTH = 255;
    private static final int TOPIC_JDK = 1;
    private static final int TOPIC_CGLIB = 2;
    private static final Pattern TYPE_DECLARATION = Pattern.compile("\\b(?:class|interface|enum|record)\\b");

    @Value("${app.kb.chunk.target-chars:600}")
    private int targetChars = 600;

    @Value("${app.kb.chunk.max-chars:800}")
    private int maxChars = 800;

    @Value("${app.kb.chunk.overlap-chars:60}")
    private int overlapChars = 60;

    @Value("${app.kb.chunk.min-chars:30}")
    private int minChars = 30;

    /**
     * 清洗并分块（管道第 4 步的纯计算部分，不落库）。
     * 流程：统计去重页眉页脚 → 识别并跳过封面/修订记录/目录页 → 按章节聚合为 Section →
     * 逐块按类型（文本/代码/表格）切分为 ChunkDraft（含 content_hash、页码、章节标题、token 估算）。
     * 若过滤导致结果为空但仍有未跳过内容，回退为仅去页眉页脚再切一次；目录/封面全过滤时保持为空。
     *
     * @param parsedDocument 解析结果（页/章节片段）
     * @return 有序去重（按 content_hash）的分块草稿，可能为空列表
     */
    @Override
    public List<ChunkDraft> chunk(ParsedDocument parsedDocument) {
        if (parsedDocument == null || parsedDocument.getSegments().isEmpty()) {
            return List.of();
        }
        List<ParsedSegment> segments = parsedDocument.getSegments();
        stripRepeatedHeadersAndFooters(segments);

        Set<Integer> skippedPages = detectSkippedPages(parsedDocument, segments);
        List<Section> sections = buildSections(segments, skippedPages);
        List<ChunkDraft> drafts = emitSections(sections);

        // 防御性兜底：如果过滤后完全没有分块，但文档确实还有未跳过内容，则不再过滤重试一次。
        // 目录/封面/修订记录全部被过滤时保持空结果，避免把目录重新写回知识库。
        if (drafts.isEmpty() && hasUnskippedContent(segments, skippedPages) && !skippedPages.isEmpty()) {
            log.warn("结构分块结果为空，回退为仅去页眉页脚的分块方式");
            drafts = emitSections(buildSections(segments, Set.of()));
        }
        log.debug("分块完成 segments={} skippedPages={} chunks={}",
                segments.size(), skippedPages.size(), drafts.size());
        return drafts;
    }

    // ------------------------------------------------------------ 文档结构

    /** 识别封面、修订记录、目录页；只跳过文档前部页面，避免误伤正文中的“目录”字样。 */
    private Set<Integer> detectSkippedPages(ParsedDocument parsedDocument, List<ParsedSegment> segments) {
        Set<Integer> skipped = new HashSet<>();
        int totalPages = parsedDocument.getPageCount();
        if (totalPages <= 0) {
            totalPages = segments.stream()
                    .map(ParsedSegment::getPageNumber)
                    .filter(java.util.Objects::nonNull)
                    .max(Integer::compareTo)
                    .orElse(0);
        }
        for (ParsedSegment segment : segments) {
            Integer page = segment.getPageNumber();
            if (page == null || segment.getText() == null) {
                continue;
            }
            String text = segment.getText();
            if (isCoverPage(text, page, totalPages)
                    || isRevisionPage(text, page)
                    || isTocPage(text)) {
                skipped.add(page);
            }
        }
        return skipped;
    }

    private boolean isCoverPage(String text, int page, int totalPages) {
        if (page != 1 || totalPages < 3) {
            return false;
        }
        String compact = text.replaceAll("\\s+", "");
        if (compact.length() > 600) {
            return false;
        }
        if (!containsAny(compact, List.of("说明书", "设计文档", "课程设计", "毕业设计",
                "文档编号", "学号", "指导教师", "学院", "专业", "作者"))) {
            return false;
        }
        return countSentenceEnds(text) <= 2;
    }

    private boolean isRevisionPage(String text, int page) {
        if (page > 6) {
            return false;
        }
        return containsAny(text, List.of("修订记录", "版本记录", "修订历史", "变更记录", "文档修订"))
                && containsAny(text, List.of("版本", "日期", "修订人", "修订说明"));
    }

    private boolean isTocPage(String text) {
        int nonBlank = 0;
        int tocLines = 0;
        for (String raw : text.split("\\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            nonBlank++;
            if (TOC_TITLE.matcher(line).matches() || TOC_LINE.matcher(line).matches()) {
                tocLines++;
            }
        }
        if (tocLines == 0) {
            return false;
        }
        return tocLines >= 2 || tocLines * 2 >= nonBlank;
    }

    private int countSentenceEnds(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (TERMINATORS.indexOf(text.charAt(i)) >= 0) {
                count++;
            }
        }
        return count;
    }

    private boolean hasUnskippedContent(List<ParsedSegment> segments, Set<Integer> skippedPages) {
        for (ParsedSegment segment : segments) {
            if (segment.getPageNumber() != null && skippedPages.contains(segment.getPageNumber())) {
                continue;
            }
            if (segment.getText() != null && !segment.getText().isBlank()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 章节聚合

    /**
     * 章节聚合：把片段流切成若干 Section（同一章节路径下聚合文本/代码/表格块）。
     * 结构化 blockType（DOCX 解析器已带章节路径）直接按块聚合；PDF/Tika 按行识别标题，
     * 用标题栈维护层级路径；无标题的跨页内容按页断开，避免无关内容拼接。
     *
     * @param segments 原始片段（页眉页脚已去除）
     * @param skippedPages 需跳过的封面/修订记录/目录页
     * @return 保持文档顺序的章节列表
     */
    private List<Section> buildSections(List<ParsedSegment> segments, Set<Integer> skippedPages) {
        List<Section> sections = new ArrayList<>();
        List<HeadingEntry> stack = new ArrayList<>();
        Section current = new Section(null);
        List<String> paragraph = new ArrayList<>();
        List<String> tableRows = new ArrayList<>();
        Integer paragraphPage = null;
        Integer tablePage = null;
        boolean tableMode = false;
        Integer lastPage = null;

        for (ParsedSegment segment : segments) {
            Integer page = segment.getPageNumber();
            if (page != null && skippedPages.contains(page)) {
                continue;
            }
            String blockType = segment.getBlockType();
            if (isStructuredBlockType(blockType)) {
                // DOCX 解析器已给出内容类型与完整章节路径：直接按块聚合，不再按行猜测标题或表格。
                if (!paragraph.isEmpty()) {
                    current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                    paragraph.clear();
                    paragraphPage = null;
                }
                if (!tableRows.isEmpty()) {
                    current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                    tableRows.clear();
                    tablePage = null;
                }
                tableMode = false;

                String structuredText = cleanStructuredText(segment.getText(), blockType);
                if (structuredText.isBlank()) {
                    continue;
                }
                String path = segment.getSectionTitle();
                if (path != null && path.isBlank()) {
                    path = null;
                }
                if (!java.util.Objects.equals(current.title, path)) {
                    if (current.hasBlocks()) {
                        sections.add(current);
                    }
                    current = new Section(path);
                }
                current.add(new Block(structuredText, blockType, page));
                if (page != null) {
                    lastPage = page;
                }
                continue;
            }

            String text = cleanSegmentText(segment.getText());
            if (text.isBlank()) {
                continue;
            }

            // 没有章节标题时无法判断跨页内容是否同一主题，按页断开，避免把不同页的无关内容拼在一起。
            if (page != null && lastPage != null && !page.equals(lastPage)
                    && current.title == null
                    && (current.hasBlocks() || !paragraph.isEmpty() || !tableRows.isEmpty())) {
                if (!paragraph.isEmpty()) {
                    current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                    paragraph.clear();
                    paragraphPage = null;
                }
                if (!tableRows.isEmpty()) {
                    current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                    tableRows.clear();
                    tablePage = null;
                }
                tableMode = false;
                sections.add(current);
                current = new Section(null);
            }
            if (page != null) {
                lastPage = page;
            }

            // DOCX 解析器已按标题样式/手动标题拆分片段，这里直接使用其章节标题与层级。
            if (segment.getSectionTitle() != null && !segment.getSectionTitle().isBlank()) {
                if (!paragraph.isEmpty()) {
                    current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                    paragraph.clear();
                    paragraphPage = null;
                }
                if (!tableRows.isEmpty()) {
                    current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                    tableRows.clear();
                    tablePage = null;
                }
                tableMode = false;
                if (current.hasBlocks()) {
                    sections.add(current);
                }
                int level = segment.getSectionLevel() == null
                        ? inferHeadingLevel(segment.getSectionTitle())
                        : Math.max(1, segment.getSectionLevel());
                updateStack(stack, segment.getSectionTitle(), level);
                current = new Section(pathOf(stack));
            }

            for (String raw : text.split("\\n", -1)) {
                if (raw.isBlank()) {
                    if (!paragraph.isEmpty()) {
                        current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                        paragraph.clear();
                        paragraphPage = null;
                    }
                    if (!tableRows.isEmpty()) {
                        current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                        tableRows.clear();
                        tablePage = null;
                    }
                    tableMode = false;
                    continue;
                }
                String line = raw.strip();
                Heading heading = detectHeading(line);
                if (heading != null) {
                    if (!paragraph.isEmpty()) {
                        current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                        paragraph.clear();
                        paragraphPage = null;
                    }
                    if (!tableRows.isEmpty()) {
                        current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                        tableRows.clear();
                        tablePage = null;
                    }
                    tableMode = false;
                    if (current.hasBlocks()) {
                        sections.add(current);
                    }
                    updateStack(stack, heading.title, heading.level);
                    current = new Section(pathOf(stack));
                    if (heading.remainder != null && !heading.remainder.isBlank()) {
                        paragraph.add(heading.remainder);
                        paragraphPage = page;
                    }
                    continue;
                }

                boolean tableLine = TABLE_ROW.matcher(line).matches();
                if (TABLE_CAPTION.matcher(line).matches()) {
                    // 表题后通常是表格行；把表题和后续行放在同一个表格块里，避免表题与表体分离。
                    if (!paragraph.isEmpty()) {
                        current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                        paragraph.clear();
                        paragraphPage = null;
                    }
                    if (tableRows.isEmpty()) {
                        tablePage = page;
                    }
                    tableRows.add(line);
                    tableMode = true;
                    continue;
                }
                if (tableLine || tableMode) {
                    if (!paragraph.isEmpty()) {
                        current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
                        paragraph.clear();
                        paragraphPage = null;
                    }
                    if (tableRows.isEmpty()) {
                        tablePage = page;
                    }
                    tableRows.add(line);
                    continue;
                }

                if (!tableRows.isEmpty()) {
                    current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
                    tableRows.clear();
                    tablePage = null;
                    tableMode = false;
                }
                if (paragraph.isEmpty()) {
                    paragraphPage = page;
                }
                paragraph.add(line);
            }
        }

        if (!paragraph.isEmpty()) {
            current.add(new Block(joinParagraph(paragraph), ParsedSegment.BLOCK_TYPE_TEXT, paragraphPage));
        }
        if (!tableRows.isEmpty()) {
            current.add(new Block(String.join("\n", tableRows), ParsedSegment.BLOCK_TYPE_TABLE, tablePage));
        }
        if (current.hasBlocks()) {
            sections.add(current);
        }
        return sections;
    }

    private boolean isStructuredBlockType(String blockType) {
        return ParsedSegment.BLOCK_TYPE_TEXT.equals(blockType)
                || ParsedSegment.BLOCK_TYPE_CODE.equals(blockType)
                || ParsedSegment.BLOCK_TYPE_TABLE.equals(blockType);
    }

    /** 结构化块的清洗：代码保留缩进与换行，文本/表格只去首尾空白与非法控制字符。 */
    private String cleanStructuredText(String text, String blockType) {
        if (text == null) {
            return "";
        }
        String normalized = decodeHtmlEntities(text).replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        if (ParsedSegment.BLOCK_TYPE_CODE.equals(blockType)) {
            String[] lines = normalized.split("\n", -1);
            StringBuilder sb = new StringBuilder(normalized.length());
            for (String line : lines) {
                String trimmed = line.replaceAll("[\\t ]+$", "");
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(trimmed);
            }
            return trimBlankEdges(sb.toString());
        }
        return normalized.strip();
    }

    private Heading detectHeading(String line) {
        String text = line.strip();
        if (text.isEmpty() || text.length() > 90) {
            return null;
        }
        if (FIGURE_CAPTION.matcher(text).matches() || TABLE_CAPTION.matcher(text).matches()) {
            return null;
        }
        if (TABLE_ROW.matcher(text).matches()) {
            return null;
        }
        if (endsWithSentencePunctuation(text)) {
            return null;
        }

        Matcher matcher = CHAPTER_HEADING.matcher(text);
        if (matcher.matches()) {
            return new Heading(text, 1, null);
        }
        matcher = NUMBERED_HEADING.matcher(text);
        if (matcher.matches()) {
            String number = matcher.group(1);
            String title = matcher.group(2).strip();
            int level = 1 + countChar(number, '.');
            if (title.length() <= 60) {
                return new Heading(number + " " + title, level, null);
            }
            // 某些 PDF 会把标题和正文挤在同一行：取第一个句子边界前的短标题作为章节名。
            int boundary = firstSentenceBoundary(title);
            if (boundary > 0 && boundary <= 60) {
                String heading = title.substring(0, boundary).strip();
                String remainder = title.substring(boundary).strip();
                return new Heading(number + " " + heading, level, remainder);
            }
            return null;
        }
        matcher = APPENDIX_HEADING.matcher(text);
        if (matcher.matches()) {
            return new Heading(text, 1, null);
        }
        matcher = CN_NUMBERED_HEADING.matcher(text);
        if (matcher.matches()) {
            return new Heading(text, 1, null);
        }
        return null;
    }

    private int inferHeadingLevel(String title) {
        if (title == null || title.isBlank()) {
            return 1;
        }
        String text = title.strip();
        if (CHAPTER_HEADING.matcher(text).matches() || APPENDIX_HEADING.matcher(text).matches()) {
            return 1;
        }
        Matcher matcher = NUMBERED_HEADING.matcher(text);
        if (matcher.matches()) {
            return 1 + countChar(matcher.group(1), '.');
        }
        if (CN_NUMBERED_HEADING.matcher(text).matches()) {
            return 1;
        }
        return 1;
    }

    private void updateStack(List<HeadingEntry> stack, String title, int level) {
        int safeLevel = Math.max(1, level);
        while (!stack.isEmpty() && stack.get(stack.size() - 1).level >= safeLevel) {
            stack.remove(stack.size() - 1);
        }
        stack.add(new HeadingEntry(title.strip(), safeLevel));
    }

    private String pathOf(List<HeadingEntry> stack) {
        if (stack.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (HeadingEntry entry : stack) {
            if (sb.length() > 0) {
                sb.append(" > ");
            }
            sb.append(entry.title);
        }
        return truncate(sb.toString());
    }

    private String joinParagraph(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String current = line.strip();
            if (current.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                char first = current.charAt(0);
                if (isAsciiAlnum(prev) && isAsciiAlnum(first)) {
                    sb.append(' ');
                } else if (prev == '。' || prev == '！' || prev == '？' || prev == '；') {
                    sb.append('\n');
                }
            }
            sb.append(current);
        }
        return sb.toString().strip();
    }

    private int firstSentenceBoundary(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (TERMINATORS.indexOf(text.charAt(i)) >= 0) {
                return i + 1;
            }
        }
        return -1;
    }

    private boolean endsWithSentencePunctuation(String text) {
        if (text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return TERMINATORS.indexOf(last) >= 0 || last == '：' || last == ':';
    }

    // ------------------------------------------------------------ 分块输出

    /**
     * 把每个章节的块序列转为最终分块草稿：逐 Section 构建待切分序列，
     * 再按 content_hash 去重输出（同一内容只保留首块，避免重复向量）。
     */
    private List<ChunkDraft> emitSections(List<Section> sections) {
        List<ChunkDraft> drafts = new ArrayList<>();
        Set<String> seenHashes = new HashSet<>();
        for (Section section : sections) {
            if (section.blocks.isEmpty()) {
                continue;
            }
            for (PendingChunk pending : buildPendingChunks(section)) {
                emit(drafts, seenHashes, pending.content, pending.page, section.title);
            }
        }
        return drafts;
    }

    /**
     * 单个章节的分块策略：维护一个缓冲 ChunkBuffer 累积文本，
     * 表格/代码单独按结构切分（表格保留表头、代码按方法边界不切开标识符）；
     * 达到 targetChars 或将超 maxChars 时冲刷为一块；末尾过短的块并入前一块（mergeShortTail）。
     * JDK 与 CGLIB 主题冲突的片段不落入同一块（topicsConflict）。
     */
    private List<PendingChunk> buildPendingChunks(Section section) {
        List<PendingChunk> pending = new ArrayList<>();
        ChunkBuffer buffer = new ChunkBuffer();
        for (Block block : section.blocks) {
            if (ParsedSegment.BLOCK_TYPE_TABLE.equals(block.type)) {
                appendTableBlock(pending, buffer, block);
            } else if (ParsedSegment.BLOCK_TYPE_CODE.equals(block.type)) {
                appendCodeBlock(pending, buffer, block);
            } else {
                appendTextBlock(pending, buffer, block);
            }
        }
        flushBuffer(pending, buffer);
        mergeShortTail(pending);
        return pending;
    }

    /**
     * 表格块入缓冲：整表不超上限可并入当前缓冲；超长时按行切分，
     * 切开的每片重复带上表头行（splitTable），保证每片单独检索时仍有表头语境。
     */
    private void appendTableBlock(List<PendingChunk> pending, ChunkBuffer buffer, Block block) {
        String tableText = trimBlankEdges(block.text);
        if (tableText.isEmpty()) {
            return;
        }
        ensureTopicCompatible(pending, buffer, tableText);
        List<String> pieces = splitTable(tableText);
        if (pieces.size() == 1 && !buffer.isEmpty()
                && buffer.length() < targetChars
                && buffer.length() + 1 + tableText.length() <= maxChars) {
            appendToBuffer(buffer, tableText, block.page, ParsedSegment.BLOCK_TYPE_TABLE, true);
            return;
        }
        flushBuffer(pending, buffer);
        for (String piece : pieces) {
            String trimmed = trimBlankEdges(piece);
            if (!trimmed.isEmpty()) {
                pending.add(new PendingChunk(trimmed, block.page,
                        ParsedSegment.BLOCK_TYPE_TABLE, topicMask(trimmed)));
            }
        }
    }

    /** 代码块入缓冲：先按逻辑单元（方法/类体）切开，超限单元再按安全行边界拆分，不切标识符 */
    private void appendCodeBlock(List<PendingChunk> pending, ChunkBuffer buffer, Block block) {
        String code = trimBlankEdges(block.text);
        if (code.isEmpty()) {
            return;
        }
        List<String> pieces = new ArrayList<>();
        for (String unit : splitCodeUnits(code)) {
            String cleaned = trimBlankEdges(unit);
            if (cleaned.isEmpty()) {
                continue;
            }
            if (cleaned.length() <= maxChars) {
                pieces.add(cleaned);
            } else {
                pieces.addAll(splitCodeByLines(cleaned));
            }
        }
        for (String piece : pieces) {
            ensureTopicCompatible(pending, buffer, piece);
            if (!buffer.isEmpty() && (buffer.length() >= targetChars
                    || buffer.length() + 1 + piece.length() > maxChars)) {
                flushBuffer(pending, buffer);
            }
            appendToBuffer(buffer, piece, block.page, ParsedSegment.BLOCK_TYPE_CODE, true);
        }
    }

    /**
     * 文本块入缓冲：整块未超 targetChars 直接拼接；超长则先按句切分，
     * 逐句追加并在冲刷时从上一块尾部按句边界回填 overlap（仅当主题兼容且总长不超上限）。
     * 主题冲突（JDK/CGLIB）时不回填重叠，直接冲刷换块。
     */
    private void appendTextBlock(List<PendingChunk> pending, ChunkBuffer buffer, Block block) {
        String text = trimBlankEdges(block.text);
        if (text.isEmpty()) {
            return;
        }
        ensureTopicCompatible(pending, buffer, text);
        if (text.length() <= targetChars) {
            if (!buffer.isEmpty() && buffer.length() + 1 + text.length() > maxChars) {
                flushBuffer(pending, buffer);
            }
            appendToBuffer(buffer, text, block.page, ParsedSegment.BLOCK_TYPE_TEXT, true);
            return;
        }
        if (!buffer.isEmpty()) {
            flushBuffer(pending, buffer);
        }
        for (String sentence : splitIntoSentences(text)) {
            if (sentence == null || sentence.isBlank()) {
                continue;
            }
            for (String piece : hardSplitText(sentence)) {
                if (piece.isEmpty()) {
                    continue;
                }
                int pieceTopic = topicMask(piece);
                if (!buffer.isEmpty() && topicsConflict(buffer.topic, pieceTopic)) {
                    flushBuffer(pending, buffer);
                } else if (!buffer.isEmpty() && (buffer.length() >= targetChars
                        || buffer.length() + piece.length() > maxChars)) {
                    String finished = buffer.content.toString();
                    flushBuffer(pending, buffer);
                    String tail = overlapTail(finished);
                    if (!tail.isEmpty()
                            && tail.length() + piece.length() <= targetChars
                            && tail.length() + piece.length() <= maxChars
                            && !topicsConflict(topicMask(tail), pieceTopic)) {
                        appendToBuffer(buffer, tail, block.page, ParsedSegment.BLOCK_TYPE_TEXT, false);
                    }
                }
                appendToBuffer(buffer, piece, block.page, ParsedSegment.BLOCK_TYPE_TEXT, false);
            }
        }
    }

    private void appendToBuffer(ChunkBuffer buffer, String piece, Integer page, String type,
                                boolean newlineSeparator) {
        if (piece == null || piece.isEmpty()) {
            return;
        }
        String value = piece;
        if (buffer.isEmpty()) {
            if (ParsedSegment.BLOCK_TYPE_TEXT.equals(type)) {
                value = value.stripLeading();
            }
            if (value.isEmpty()) {
                return;
            }
            buffer.page = page;
        } else if (newlineSeparator) {
            buffer.content.append('\n');
        }
        buffer.content.append(value);
        buffer.type = type;
        buffer.topic |= topicMask(value);
    }

    private void flushBuffer(List<PendingChunk> pending, ChunkBuffer buffer) {
        if (buffer.isEmpty()) {
            buffer.reset();
            return;
        }
        String content = trimBlankEdges(buffer.content.toString());
        if (!content.isEmpty()) {
            pending.add(new PendingChunk(content, buffer.page, buffer.type, buffer.topic));
        }
        buffer.reset();
    }

    /** 末尾过短（<minChars）的非表格块并入前一块，避免碎片块；超长或主题不可合并时保持原样 */
    private void mergeShortTail(List<PendingChunk> pending) {
        if (pending.size() < 2) {
            return;
        }
        int lastIndex = pending.size() - 1;
        PendingChunk last = pending.get(lastIndex);
        PendingChunk previous = pending.get(lastIndex - 1);
        if (ParsedSegment.BLOCK_TYPE_TABLE.equals(last.type)
                || ParsedSegment.BLOCK_TYPE_TABLE.equals(previous.type)) {
            return;
        }
        if (last.content.length() >= minChars) {
            return;
        }
        if (previous.content.length() + 1 + last.content.length() > maxChars) {
            return;
        }
        if (!topicsMergeable(previous.topic, last.topic)) {
            return;
        }
        String merged = previous.content + "\n" + last.content;
        pending.set(lastIndex - 1, new PendingChunk(merged, previous.page, previous.type,
                previous.topic | last.topic));
        pending.remove(lastIndex);
    }

    private void ensureTopicCompatible(List<PendingChunk> pending, ChunkBuffer buffer, String next) {
        if (buffer.isEmpty()) {
            return;
        }
        if (topicsConflict(buffer.topic, topicMask(next))) {
            flushBuffer(pending, buffer);
        }
    }

    /** JDK 动态代理与 CGLIB 动态代理属于不同主题，不得落入同一个 Chunk。 */
    private boolean topicsConflict(int bufferMask, int pieceMask) {
        if (bufferMask == 0 || pieceMask == 0) {
            return false;
        }
        if (pieceMask == (TOPIC_JDK | TOPIC_CGLIB)) {
            return true;
        }
        if ((pieceMask & TOPIC_JDK) != 0 && (bufferMask & TOPIC_CGLIB) != 0) {
            return true;
        }
        return (pieceMask & TOPIC_CGLIB) != 0 && (bufferMask & TOPIC_JDK) != 0;
    }

    private boolean topicsMergeable(int firstMask, int secondMask) {
        if (firstMask == 0 || secondMask == 0) {
            return true;
        }
        return (firstMask & secondMask) != 0;
    }

    private int topicMask(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int mask = 0;
        if (lower.contains("jdk") || lower.contains("invocationhandler")
                || lower.contains("jdkproxy") || lower.contains("newproxyinstance")) {
            mask |= TOPIC_JDK;
        }
        if (lower.contains("cglib") || lower.contains("enhancer")
                || lower.contains("methodinterceptor")) {
            mask |= TOPIC_CGLIB;
        }
        return mask;
    }

    /**
     * 代码按逻辑单元切分：无大括号时退化为按行；有类型声明（class/interface 等）时
     * 以类体深度 1 为边界切出成员单元，否则以大括号归零为边界，尽量不拆散方法体。
     * 逐行扫描用 scanCodeLine 跳过字符串与块注释，避免把注释里的花括号计入深度。
     */
    private List<String> splitCodeUnits(String code) {
        String normalized = code.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        boolean hasBrace = false;
        boolean hasTypeDeclaration = false;
        boolean inBlockComment = false;
        for (String line : lines) {
            CodeLineScan scan = scanCodeLine(line, 0, inBlockComment);
            inBlockComment = scan.inBlockComment;
            if (scan.opened || scan.closed || scan.unmatchedClose) {
                hasBrace = true;
            }
            if (TYPE_DECLARATION.matcher(scan.code).find()) {
                hasTypeDeclaration = true;
            }
        }
        if (!hasBrace) {
            List<String> lineUnits = new ArrayList<>();
            for (String line : lines) {
                String cleaned = line.replaceAll("[\\t ]+$", "");
                if (!cleaned.isBlank()) {
                    lineUnits.add(cleaned);
                }
            }
            return lineUnits;
        }
        int splitDepth = hasTypeDeclaration ? 1 : 0;
        List<String> units = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        inBlockComment = false;
        for (String raw : lines) {
            String line = raw.replaceAll("[\\t ]+$", "");
            int depthBefore = depth;
            CodeLineScan scan = scanCodeLine(line, depth, inBlockComment);
            inBlockComment = scan.inBlockComment;
            depth = scan.depth;
            boolean strayClassClose = splitDepth == 1 && line.strip().equals("}")
                    && current.length() == 0 && scan.closed && depth == 0;
            if ((scan.unmatchedClose || strayClassClose) && current.length() == 0 && !units.isEmpty()) {
                int lastIndex = units.size() - 1;
                units.set(lastIndex, units.get(lastIndex) + "\n" + line);
                continue;
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(line);
            boolean closedUnit = false;
            if (splitDepth == 1) {
                if (depthBefore > 1 && depth == 1 && scan.closed) {
                    closedUnit = true;
                } else if (depthBefore == 1 && depth == 0 && scan.closed) {
                    closedUnit = true;
                } else if (depthBefore == 1 && depth == 1 && scan.opened && scan.closed) {
                    closedUnit = true;
                }
            } else if (depthBefore > 0 && depth == 0 && scan.closed) {
                closedUnit = true;
            } else if (depthBefore == 0 && depth == 0 && scan.opened && scan.closed) {
                closedUnit = true;
            }
            if (closedUnit) {
                String unit = trimBlankEdges(current.toString());
                if (!unit.isEmpty()) {
                    units.add(unit);
                }
                current.setLength(0);
            }
        }
        String remaining = trimBlankEdges(current.toString());
        if (!remaining.isEmpty()) {
            units.add(remaining);
        }
        return units;
    }

    private CodeLineScan scanCodeLine(String line, int startDepth, boolean inBlockComment) {
        CodeLineScan result = new CodeLineScan();
        int depth = startDepth;
        boolean inBlock = inBlockComment;
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inBlock) {
                if (c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
                    inBlock = false;
                    i++;
                }
                continue;
            }
            if (quote != 0) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '/' && i + 1 < line.length()) {
                char next = line.charAt(i + 1);
                if (next == '/') {
                    break;
                }
                if (next == '*') {
                    inBlock = true;
                    i++;
                    continue;
                }
            }
            if (c == '"' || c == '\'') {
                quote = c;
                continue;
            }
            result.code.append(c);
            if (c == '{') {
                depth++;
                result.opened = true;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    result.closed = true;
                } else {
                    result.unmatchedClose = true;
                }
            }
        }
        result.depth = depth;
        result.inBlockComment = inBlock;
        return result;
    }

    /**
     * 超长代码单元只按行边界拆分。优先在类体/顶层成员边界处断开，尽量不把方法体拆开；
     * 若单个超长方法内部没有可用边界，则退化为按行边界切分，仍不切开标识符或单行内容。
     */
    private List<String> splitCodeByLines(String unit) {
        String[] rawLines = unit.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        int first = 0;
        int last = rawLines.length;
        while (first < last && rawLines[first].isBlank()) {
            first++;
        }
        while (last > first && rawLines[last - 1].isBlank()) {
            last--;
        }
        if (first >= last) {
            return List.of();
        }
        String[] lines = new String[last - first];
        for (int i = first; i < last; i++) {
            lines[i - first] = rawLines[i].replaceAll("[\\t ]+$", "");
        }
        int[] depthAfter = new int[lines.length];
        int depth = 0;
        boolean inBlock = false;
        boolean hasType = false;
        for (int i = 0; i < lines.length; i++) {
            CodeLineScan scan = scanCodeLine(lines[i], depth, inBlock);
            depth = scan.depth;
            inBlock = scan.inBlockComment;
            depthAfter[i] = depth;
            if (TYPE_DECLARATION.matcher(scan.code).find()) {
                hasType = true;
            }
        }
        int safeDepth = hasType ? 1 : 0;
        List<String> pieces = new ArrayList<>();
        int start = 0;
        while (start < lines.length) {
            int maxFit = start;
            int length = 0;
            for (int i = start; i < lines.length; i++) {
                int add = i == start ? lines[i].length() : 1 + lines[i].length();
                if (length + add > maxChars && i > start) {
                    break;
                }
                if (length + add > maxChars && i == start && lines[i].length() > maxChars) {
                    break;
                }
                length += add;
                maxFit = i;
            }
            if (maxFit == start && lines[start].length() > maxChars) {
                // 单行超长：保持整行，不截断标识符/表达式。
                pieces.add(lines[start]);
                start++;
                continue;
            }
            int split = -1;
            for (int i = maxFit; i >= start; i--) {
                if (isSafeCodeBoundary(lines, depthAfter, i, safeDepth)) {
                    split = i;
                    break;
                }
            }
            if (split < 0) {
                split = maxFit;
            }
            String piece = trimBlankEdges(String.join("\n",
                    java.util.Arrays.copyOfRange(lines, start, split + 1)));
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }
            start = split + 1;
        }
        return pieces;
    }

    private boolean isSafeCodeBoundary(String[] lines, int[] depthAfter, int index, int safeDepth) {
        if (depthAfter[index] > safeDepth) {
            return false;
        }
        String current = lines[index].strip();
        if (current.startsWith("@") || current.startsWith("//")
                || current.startsWith("*") || current.endsWith("*/")) {
            // 注解/注释应跟随下一个声明，不能作为分块末尾；除非已是最后一行。
            for (int next = index + 1; next < lines.length; next++) {
                if (lines[next].isBlank()) {
                    continue;
                }
                String nextLine = lines[next].strip();
                return nextLine.startsWith("@") || nextLine.startsWith("//")
                        || nextLine.startsWith("*");
            }
        }
        return true;
    }

    private String trimBlankEdges(String text) {
        if (text == null) {
            return "";
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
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
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(lines[i].replaceAll("[\\t ]+$", ""));
        }
        return sb.toString();
    }

    private List<String> splitTable(String text) {
        String cleaned = text.strip();
        if (cleaned.length() <= maxChars) {
            return List.of(cleaned);
        }
        String[] rawRows = cleaned.split("\\n", -1);
        List<String> rows = new ArrayList<>();
        for (String rawRow : rawRows) {
            String line = rawRow.strip();
            if (!line.isEmpty()) {
                rows.add(line);
            }
        }
        if (rows.size() <= 1) {
            return hardSplitText(cleaned);
        }
        String header = rows.get(0);
        String repeatedHeader = header.length() <= maxChars ? header : null;
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            String row = rows.get(i);
            boolean isHeader = i == 0;
            if (row.length() > maxChars) {
                if (current.length() > 0) {
                    pieces.add(current.toString());
                    current.setLength(0);
                }
                List<String> rowPieces = hardSplitText(row);
                for (String rowPiece : rowPieces) {
                    if (rowPiece.isEmpty()) {
                        continue;
                    }
                    if (!isHeader && repeatedHeader != null
                            && repeatedHeader.length() + 1 + rowPiece.length() <= maxChars) {
                        pieces.add(repeatedHeader + "\n" + rowPiece);
                    } else {
                        pieces.add(rowPiece);
                    }
                }
                continue;
            }
            boolean headerPrepended = false;
            if (current.length() > 0
                    && current.length() + 1 + row.length() > maxChars) {
                pieces.add(current.toString());
                current.setLength(0);
                if (!isHeader && repeatedHeader != null
                        && repeatedHeader.length() + 1 + row.length() <= maxChars) {
                    current.append(repeatedHeader).append('\n');
                    headerPrepended = true;
                }
            }
            if (current.length() > 0 && !headerPrepended) {
                current.append('\n');
            }
            current.append(row);
        }
        if (current.length() > 0) {
            pieces.add(current.toString());
        }
        return pieces.isEmpty() ? hardSplitText(cleaned) : pieces;
    }

    /**
     * 取上一块尾部作为重叠：从末尾向前找句末标点，截取长度不超过 overlapChars
     * 且不小于 MIN_OVERLAP 的完整句子尾巴；找不到合适句边界则返回空（不硬截）。
     */
    private String overlapTail(String chunk) {
        if (overlapChars < MIN_OVERLAP) {
            return "";
        }
        String text = chunk.stripTrailing();
        if (text.length() <= overlapChars) {
            return "";
        }
        int end = text.length();
        int start = -1;
        for (int i = end - 1; i >= 0; i--) {
            char c = text.charAt(i);
            boolean boundary = TERMINATORS.indexOf(c) >= 0 || (c == '.' && isSentenceDot(text, i));
            if (!boundary) {
                continue;
            }
            int candidate = i + 1;
            while (candidate < end && Character.isWhitespace(text.charAt(candidate))) {
                candidate++;
            }
            int length = end - candidate;
            if (length == 0) {
                continue;
            }
            if (length <= overlapChars) {
                start = candidate;
            } else {
                break;
            }
        }
        if (start < 0) {
            return "";
        }
        String tail = text.substring(start).strip();
        return tail.length() >= MIN_OVERLAP ? tail : "";
    }

    /** 无标点超长文本按上限硬切；代码不走此方法，避免截断标识符。 */
    private List<String> hardSplitText(String content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        if (content.length() <= maxChars) {
            return List.of(content);
        }
        List<String> pieces = new ArrayList<>();
        int offset = 0;
        while (offset < content.length()) {
            int end = Math.min(offset + maxChars, content.length());
            if (end < content.length() && end > offset + 1
                    && Character.isLowSurrogate(content.charAt(end))) {
                end--;
            }
            pieces.add(content.substring(offset, end));
            offset = end;
        }
        return pieces;
    }

    /**
     * 输出单个分块：清洗空白后计算 SHA-256，重复内容（同文档内 hash 已出现）直接丢弃，
     * 避免向量库出现重复块；并填入页码、章节标题（截断 255 字符）与 token 估算。
     */
    private void emit(List<ChunkDraft> drafts, Set<String> seenHashes, String content,
                      Integer pageNumber, String sectionTitle) {
        String cleaned = trimBlankEdges(content);
        if (cleaned.isEmpty()) {
            return;
        }
        String hash = sha256(cleaned);
        if (!seenHashes.add(hash)) {
            return;
        }
        ChunkDraft draft = new ChunkDraft();
        draft.setContent(cleaned);
        draft.setContentHash(hash);
        draft.setPageNumber(pageNumber);
        draft.setSectionTitle(truncate(sectionTitle));
        draft.setTokenCount(estimateTokens(cleaned));
        drafts.add(draft);
    }

    // ------------------------------------------------------------ 文本切分

    /**
     * 句级切分：先按换行拆行，再按中英文句末标点切成句子单元。
     */
    private List<String> splitIntoSentences(String text) {
        List<String> sentences = new ArrayList<>();
        for (String line : text.split("\\n+")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            int start = 0;
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (TERMINATORS.indexOf(c) >= 0) {
                    int end = i + 1;
                    while (end < trimmed.length() && TERMINATORS.indexOf(trimmed.charAt(end)) >= 0) {
                        end++;
                    }
                    sentences.add(trimmed.substring(start, end));
                    start = end;
                    i = end - 1;
                } else if (c == '.' && isSentenceDot(trimmed, i)) {
                    sentences.add(trimmed.substring(start, i + 1));
                    start = i + 1;
                }
            }
            if (start < trimmed.length()) {
                sentences.add(trimmed.substring(start));
            }
        }
        return sentences;
    }

    /** 英文句点：后面是空白或行尾，且不是小数点/缩写常见形式。 */
    private boolean isSentenceDot(String text, int index) {
        boolean nextIsBoundary = index + 1 >= text.length() || Character.isWhitespace(text.charAt(index + 1));
        if (!nextIsBoundary) {
            return false;
        }
        if (index > 0 && Character.isDigit(text.charAt(index - 1)) && index + 1 < text.length()) {
            return false;
        }
        int letters = 0;
        for (int i = index - 1; i >= 0 && letters < 2; i--) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                letters++;
            } else {
                break;
            }
        }
        return letters >= 2;
    }

    private String cleanSegmentText(String text) {
        if (text == null) {
            return "";
        }
        text = decodeHtmlEntities(text);
        List<String> cleaned = new ArrayList<>();
        for (String line : text.split("\\n", -1)) {
            String trimmed = line.strip().replaceAll("[\\t ]{2,}", " ");
            if (PAGE_NUMBER_LINE.matcher(trimmed).matches()) {
                continue;
            }
            if (trimmed.isEmpty()) {
                if (!cleaned.isEmpty() && !cleaned.get(cleaned.size() - 1).isEmpty()) {
                    cleaned.add("");
                }
                continue;
            }
            cleaned.add(trimmed);
        }
        return String.join("\n", cleaned).strip();
    }

    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(?:[xX]([0-9a-fA-F]+)|(\\d+));?");
    private static final Pattern NAMED_ENTITY = Pattern.compile("&([a-zA-Z][a-zA-Z0-9]+);");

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
            if (codePoint > 0 && codePoint <= 0x10FFFF
                    && !(codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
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

    // ------------------------------------------------------------ 页眉页脚

    /**
     * 去页眉页脚：同一行出现在半数以上页面（且至少 3 页）的首行或尾行时，视为页眉/页脚删除。
     * 只处理带页码的片段（PDF），不误伤正文。
     */
    private void stripRepeatedHeadersAndFooters(List<ParsedSegment> segments) {
        List<ParsedSegment> paged = segments.stream()
                .filter(s -> s.getPageNumber() != null && s.getText() != null)
                .toList();
        if (paged.size() < 3) {
            return;
        }
        Map<String, Integer> counters = new HashMap<>();
        for (ParsedSegment segment : paged) {
            for (String candidate : edgeLines(segment.getText())) {
                counters.merge(normalizeEdgeLine(candidate), 1, Integer::sum);
            }
        }
        int threshold = Math.max(3, (int) Math.ceil(paged.size() * 0.5));
        Set<String> repeated = new HashSet<>();
        counters.forEach((line, count) -> {
            if (count >= threshold) {
                repeated.add(line);
            }
        });
        if (repeated.isEmpty()) {
            return;
        }
        for (ParsedSegment segment : paged) {
            String[] lines = segment.getText().split("\\n", -1);
            int first = firstNonBlank(lines, 0, lines.length);
            int last = firstNonBlank(lines, lines.length - 1, -1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                if ((i == first || i == last) && repeated.contains(normalizeEdgeLine(lines[i]))) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(lines[i]);
            }
            segment.setText(sb.toString());
        }
        log.debug("已去除重复页眉页脚 {} 条", repeated.size());
    }

    private List<String> edgeLines(String text) {
        String[] lines = text.split("\\n", -1);
        int first = firstNonBlank(lines, 0, lines.length);
        int last = firstNonBlank(lines, lines.length - 1, -1);
        List<String> result = new ArrayList<>(2);
        if (first >= 0) {
            result.add(lines[first]);
        }
        if (last >= 0 && last != first) {
            result.add(lines[last]);
        }
        return result;
    }

    private int firstNonBlank(String[] lines, int from, int to) {
        int step = to > from ? 1 : -1;
        for (int i = from; step > 0 ? i < to : i > to; i += step) {
            if (!lines[i].isBlank()) {
                return i;
            }
        }
        return -1;
    }

    private String normalizeEdgeLine(String line) {
        return line == null ? "" : line.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------ 工具

    private int separatorLength(StringBuilder buffer, String next) {
        if (buffer.length() == 0 || next.isEmpty()) {
            return 0;
        }
        char prev = buffer.charAt(buffer.length() - 1);
        char first = next.charAt(0);
        return isAsciiAlnum(prev) && isAsciiAlnum(first) ? 1 : 0;
    }

    private boolean isAsciiAlnum(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private boolean containsAny(String text, List<String> needles) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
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

    private String truncate(String sectionTitle) {
        if (sectionTitle == null) {
            return null;
        }
        String trimmed = sectionTitle.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= MAX_SECTION_TITLE_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_SECTION_TITLE_LENGTH);
    }

    private int estimateTokens(String text) {
        int tokens = 0;
        boolean inWord = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                tokens++;
                inWord = false;
            } else if (Character.isLetterOrDigit(c)) {
                if (!inWord) {
                    tokens++;
                    inWord = true;
                }
            } else {
                inWord = false;
            }
        }
        return Math.max(1, tokens);
    }

    private boolean isCjk(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF')
                || (c >= '\u3400' && c <= '\u4DBF')
                || (c >= '\uF900' && c <= '\uFAFF');
    }

    private String sha256(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static final class Heading {
        private final String title;
        private final int level;
        private final String remainder;

        private Heading(String title, int level, String remainder) {
            this.title = title;
            this.level = level;
            this.remainder = remainder;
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

    private static final class Section {
        private final String title;
        private final List<Block> blocks = new ArrayList<>();

        private Section(String title) {
            this.title = title;
        }

        private void add(Block block) {
            if (block != null && block.text != null && !block.text.isBlank()) {
                blocks.add(block);
            }
        }

        private boolean hasBlocks() {
            return !blocks.isEmpty();
        }
    }

    private static final class Block {
        private final String text;
        private final String type;
        private final Integer page;

        private Block(String text, String type, Integer page) {
            this.text = text;
            this.type = type;
            this.page = page;
        }
    }

    private static final class PendingChunk {
        private final String content;
        private final Integer page;
        private final String type;
        private final int topic;

        private PendingChunk(String content, Integer page, String type, int topic) {
            this.content = content;
            this.page = page;
            this.type = type;
            this.topic = topic;
        }
    }

    private static final class ChunkBuffer {
        private final StringBuilder content = new StringBuilder();
        private Integer page;
        private String type = ParsedSegment.BLOCK_TYPE_TEXT;
        private int topic;

        private boolean isEmpty() {
            return content.length() == 0;
        }

        private int length() {
            return content.length();
        }

        private void reset() {
            content.setLength(0);
            page = null;
            type = ParsedSegment.BLOCK_TYPE_TEXT;
            topic = 0;
        }
    }

    private static final class CodeLineScan {
        private final StringBuilder code = new StringBuilder();
        private int depth;
        private boolean inBlockComment;
        private boolean opened;
        private boolean closed;
        private boolean unmatchedClose;
    }
}
