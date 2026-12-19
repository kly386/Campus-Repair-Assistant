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
import java.util.regex.Pattern;

/**
 * 分块实现：去页眉页脚 → 句级切分 → 目标长度聚合 → 句边界重叠。
 *
 * <p>默认目标 800 字符、上限 1200、重叠 100，可通过 app.kb.chunk.* 调整。
 * 中文按字、英文按词估算 token，仅用于展示与排序，不参与精确计费。
 */
@Slf4j
@Service
public class ChunkingServiceImpl implements ChunkingService {

    /** 纯页码行：3 / - 3 - / 第 3 页 / Page 3 of 10 */
    private static final Pattern PAGE_NUMBER_LINE = Pattern.compile(
            "^(?:[-—\\s]*\\d+[-—\\s]*|第\\s*\\d+\\s*页(?:\\s*/\\s*共\\s*\\d+\\s*页)?|page\\s+\\d+(?:\\s+of\\s+\\d+)?)$",
            Pattern.CASE_INSENSITIVE);

    private static final String TERMINATORS = "。！？!?；;";

    @Value("${app.kb.chunk.target-chars:800}")
    private int targetChars = 800;

    @Value("${app.kb.chunk.max-chars:1200}")
    private int maxChars = 1200;

    @Value("${app.kb.chunk.overlap-chars:100}")
    private int overlapChars = 100;

    @Value("${app.kb.chunk.min-chars:40}")
    private int minChars = 40;

    /** 重叠片段最短长度，太短的重叠没有召回价值 */
    private static final int MIN_OVERLAP = 20;

    private static final int MAX_SECTION_TITLE_LENGTH = 255;

    @Override
    public List<ChunkDraft> chunk(ParsedDocument parsedDocument) {
        if (parsedDocument == null || parsedDocument.getSegments().isEmpty()) {
            return List.of();
        }
        List<ParsedSegment> segments = parsedDocument.getSegments();
        stripRepeatedHeadersAndFooters(segments);

        List<ChunkDraft> drafts = new ArrayList<>();
        Set<String> seenHashes = new HashSet<>();
        for (ParsedSegment segment : segments) {
            String text = cleanSegmentText(segment.getText());
            if (text.isBlank()) {
                continue;
            }
            for (String content : aggregate(splitIntoSentences(text))) {
                for (String piece : hardSplit(content)) {
                    emit(drafts, seenHashes, piece, segment.getPageNumber(), segment.getSectionTitle());
                }
            }
        }
        log.debug("分块完成 segments={} chunks={}", segments.size(), drafts.size());
        return drafts;
    }

    // ------------------------------------------------------------ 分块核心

    /**
     * 句子聚合：累计到目标长度即切块，下一块以句边界重叠开头；末尾过短的块合并回上一块。
     */
    private List<String> aggregate(List<String> sentences) {
        List<String> chunks = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        for (String sentence : sentences) {
            String current = sentence.strip();
            if (current.isEmpty()) {
                continue;
            }
            if (buffer.length() > 0
                    && buffer.length() + separatorLength(buffer, current) + current.length() > targetChars) {
                String finished = buffer.toString();
                chunks.add(finished);
                String tail = overlapTail(finished);
                buffer.setLength(0);
                if (!tail.isEmpty() && tail.length() + current.length() + 1 <= maxChars) {
                    buffer.append(tail);
                }
            }
            if (buffer.length() > 0 && separatorLength(buffer, current) > 0) {
                buffer.append(' ');
            }
            buffer.append(current);
        }
        if (buffer.length() > 0) {
            chunks.add(buffer.toString());
        }

        // 尾块过短时合并回上一块，避免产生无检索价值的碎片
        if (chunks.size() >= 2) {
            int lastIndex = chunks.size() - 1;
            String last = chunks.get(lastIndex);
            String previous = chunks.get(lastIndex - 1);
            if (last.length() < minChars && previous.length() + 1 + last.length() <= maxChars) {
                chunks.set(lastIndex - 1, previous + "\n" + last);
                chunks.remove(lastIndex);
            }
        }
        return chunks;
    }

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

    /** 取块尾一段作为下一块的重叠前缀，尽量从完整句子开始 */
    private String overlapTail(String chunk) {
        if (overlapChars <= 0 || chunk.length() <= overlapChars + MIN_OVERLAP) {
            return "";
        }
        int start = chunk.length() - overlapChars;
        for (int i = Math.max(0, start - 1); i < chunk.length() - MIN_OVERLAP; i++) {
            if (TERMINATORS.indexOf(chunk.charAt(i)) >= 0) {
                start = i + 1;
                break;
            }
        }
        String tail = chunk.substring(start).strip();
        return tail.length() >= MIN_OVERLAP ? tail : "";
    }

    /** 超长且无标点的块硬切，保证单块不超过上限 */
    private List<String> hardSplit(String content) {
        String cleaned = content.strip();
        if (cleaned.length() <= maxChars) {
            return List.of(cleaned);
        }
        List<String> pieces = new ArrayList<>();
        int offset = 0;
        while (offset < cleaned.length()) {
            int end = Math.min(offset + maxChars, cleaned.length());
            pieces.add(cleaned.substring(offset, end));
            offset = end;
        }
        return pieces;
    }

    private void emit(List<ChunkDraft> drafts, Set<String> seenHashes, String content,
                      Integer pageNumber, String sectionTitle) {
        String cleaned = content.strip();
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

    /**
     * 句级切分：先按换行拆行，再按中英文句末标点切成句子单元。
     * 每个句子单元尽量不跨页/跨章节。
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
                    // 连续标点（如“？！”）并入同一句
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

    /** 英文句点：后面是空白或行尾，且不是小数点/缩写常见形式 */
    private boolean isSentenceDot(String text, int index) {
        boolean nextIsBoundary = index + 1 >= text.length() || Character.isWhitespace(text.charAt(index + 1));
        if (!nextIsBoundary) {
            return false;
        }
        if (index > 0 && Character.isDigit(text.charAt(index - 1)) && index + 1 < text.length()) {
            return false;
        }
        // 单字母缩写（如 "e.g." / "Mr."）不切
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
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\\n")) {
            String trimmed = line.strip().replaceAll("[\\t ]{2,}", " ");
            if (trimmed.isEmpty() || PAGE_NUMBER_LINE.matcher(trimmed).matches()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(trimmed);
        }
        return sb.toString();
    }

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

    // ---------------------------------------------------------------- 工具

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
}
