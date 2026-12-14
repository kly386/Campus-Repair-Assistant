package com.example.campusrepair.search.util;

import org.springframework.web.util.HtmlUtils;

/**
 * ES 高亮片段安全渲染工具。
 *
 * <p>ES 返回的高亮片段里混有原始业务文本，直接 v-html 会有 XSS 风险。
 * 这里先让 ES 用生僻占位符包裹命中词，再整体 HTML 转义，最后只把占位符换成
 * {@code <mark>}，因此用户原文里的 &lt;script&gt; 不会被浏览器执行。</p>
 */
public final class HighlightUtils {

    public static final String PRE_TAG = "__HL_S__";
    public static final String POST_TAG = "__HL_E__";

    private HighlightUtils() {
    }

    public static String toSafeHtml(String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return "";
        }
        String escaped = HtmlUtils.htmlEscape(fragment);
        return escaped.replace(PRE_TAG, "<mark>").replace(POST_TAG, "</mark>");
    }

    public static String stripTags(String fragment) {
        if (fragment == null) {
            return "";
        }
        return fragment.replace(PRE_TAG, "").replace(POST_TAG, "");
    }
}
