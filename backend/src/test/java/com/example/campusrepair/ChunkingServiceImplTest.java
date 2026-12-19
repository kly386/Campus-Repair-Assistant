package com.example.campusrepair;

import com.example.campusrepair.dto.ChunkDraft;
import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.dto.ParsedSegment;
import com.example.campusrepair.service.impl.ChunkingServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 步：清洗与分块单测。
 */
class ChunkingServiceImplTest {

    private ChunkingServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ChunkingServiceImpl();
        ReflectionTestUtils.setField(service, "targetChars", 800);
        ReflectionTestUtils.setField(service, "maxChars", 1200);
        ReflectionTestUtils.setField(service, "overlapChars", 100);
        ReflectionTestUtils.setField(service, "minChars", 40);
    }

    private ParsedDocument doc(ParsedSegment... segments) {
        ParsedDocument parsed = new ParsedDocument();
        for (ParsedSegment segment : segments) {
            parsed.addSegment(segment);
        }
        return parsed;
    }

    private String sentence(String prefix, int chars) {
        return prefix + "故".repeat(Math.max(0, chars - prefix.length() - 1)) + "。";
    }

    @Test
    void returnsEmptyForEmptyDocument() {
        assertTrue(service.chunk(new ParsedDocument()).isEmpty());
        assertTrue(service.chunk(null).isEmpty());
    }

    @Test
    void keepsPageAndSectionMetadata() {
        ParsedDocument parsed = doc(new ParsedSegment("空调不制冷时，先检查滤网是否堵塞。", 3, "第一章 空调维修"));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertEquals(1, chunks.size());
        ChunkDraft chunk = chunks.get(0);
        assertEquals(3, chunk.getPageNumber());
        assertEquals("第一章 空调维修", chunk.getSectionTitle());
        assertEquals(64, chunk.getContentHash().length());
        assertNotNull(chunk.getTokenCount());
        assertTrue(chunk.getTokenCount() > 0);
    }

    @Test
    void splitsLongTextAndKeepsSentenceBoundaryOverlap() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            text.append(sentence("第" + i + "条维修步骤说明", 100));
        }

        List<ChunkDraft> chunks = service.chunk(doc(new ParsedSegment(text.toString(), 1, "维修步骤")));

        assertTrue(chunks.size() > 1);
        for (ChunkDraft chunk : chunks) {
            assertTrue(chunk.getContent().length() <= 1200,
                    "chunk 超长: " + chunk.getContent().length());
        }
        for (int i = 1; i < chunks.size(); i++) {
            String previous = chunks.get(i - 1).getContent();
            String head = chunks.get(i).getContent().substring(0, 20);
            assertTrue(previous.contains(head), "第 " + i + " 块缺少与上一块的重叠");
        }
    }

    @Test
    void mergesShortTailWhenOverlapDisabled() {
        ReflectionTestUtils.setField(service, "overlapChars", 0);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            text.append(sentence("步骤" + i, 100));
        }
        text.append("结束时请断电。");

        List<ChunkDraft> chunks = service.chunk(doc(new ParsedSegment(text.toString(), 1, null)));

        assertEquals(1, chunks.size(), "过短尾块应合并回上一块");
    }

    @Test
    void removesRepeatedHeadersFootersAcrossPages() {
        ParsedDocument parsed = doc(
                new ParsedSegment("校园维修手册\n第一页正文：空调滤网需要每月清洗一次。\n- 1 -", 1, null),
                new ParsedSegment("校园维修手册\n第二页正文：制冷剂不足时需联系专业人员加注。\n- 2 -", 2, null),
                new ParsedSegment("校园维修手册\n第三页正文：电路跳闸先断开总电源再排查。\n- 3 -", 3, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertEquals(3, chunks.size());
        for (ChunkDraft chunk : chunks) {
            assertFalse(chunk.getContent().contains("校园维修手册"), "页眉未去除: " + chunk.getContent());
            assertFalse(chunk.getContent().contains("- 1 -"));
            assertFalse(chunk.getContent().contains("- 2 -"));
        }
        assertEquals(1, chunks.get(0).getPageNumber());
    }

    @Test
    void stripsPageNumberLines() {
        ParsedDocument parsed = doc(new ParsedSegment(
                "第 3 页\n正文：更换损坏的灯管前先关闭电源开关，避免触电。\nPage 4 of 10\n- 5 -", 3, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertEquals(1, chunks.size());
        String content = chunks.get(0).getContent();
        assertFalse(content.contains("第 3 页"));
        assertFalse(content.contains("Page 4 of 10"));
        assertFalse(content.contains("- 5 -"));
        assertTrue(content.contains("更换损坏的灯管"));
    }

    @Test
    void deduplicatesIdenticalContent() {
        ParsedDocument parsed = doc(
                new ParsedSegment("同一段模板说明，内容完全一致，不应重复入库。", 1, null),
                new ParsedSegment("同一段模板说明，内容完全一致，不应重复入库。", 2, null));

        assertEquals(1, service.chunk(parsed).size());
    }

    @Test
    void hardSplitsUnpunctuatedLongText() {
        ParsedDocument parsed = doc(new ParsedSegment("无标点".repeat(500), 1, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertTrue(chunks.size() > 1);
        for (ChunkDraft chunk : chunks) {
            assertTrue(chunk.getContent().length() <= 1200);
        }
    }

    @Test
    void ignoresWhitespaceOnlySegments() {
        assertTrue(service.chunk(doc(new ParsedSegment("   \n\t ", 1, null))).isEmpty());
    }

    @Test
    void skipsCoverRevisionAndTocPages() {
        ParsedDocument parsed = doc(
                new ParsedSegment("软件系统设计说明书\n课程设计\n学号 2024110529\n指导教师 张三", 1, null),
                new ParsedSegment("文档修订记录\n版本 日期 修订人 修订说明\nV1.0 2026-12-10 张三 完成初稿", 2, null),
                new ParsedSegment("目 录\n1 引言 .................................................. 3\n"
                        + "1.1 编写目的 ............................................ 3\n"
                        + "2 需求分析 .............................................. 6", 3, null),
                new ParsedSegment("1 引言\n1.1 编写目的\n本文档用于说明校园维修系统的设计。", 4, null));
        parsed.setPageCount(6);

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertEquals(1, chunks.size());
        ChunkDraft chunk = chunks.get(0);
        assertEquals(4, chunk.getPageNumber());
        assertEquals("1 引言 > 1.1 编写目的", chunk.getSectionTitle());
        assertFalse(chunk.getContent().contains("文档修订记录"));
        assertFalse(chunk.getContent().contains("目 录"));
        assertFalse(chunk.getContent().contains("...."));
    }

    @Test
    void keepsSectionPathAcrossHeadingLevels() {
        ParsedDocument parsed = doc(new ParsedSegment(
                "3 静态设计\n3.1 系统总体架构\n系统采用四层架构，表现层负责页面展示。\n"
                        + "3.1.1 页面结构\n页面分为首页、工单页和个人中心。\n"
                        + "3.2 模块划分\n系统拆分为认证、报修、派单和统计模块。", 8, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertTrue(chunks.size() >= 3);
        assertEquals("3 静态设计 > 3.1 系统总体架构", chunks.get(0).getSectionTitle());
        assertEquals("3 静态设计 > 3.1 系统总体架构 > 3.1.1 页面结构", chunks.get(1).getSectionTitle());
        assertEquals("3 静态设计 > 3.2 模块划分", chunks.get(2).getSectionTitle());
        assertEquals(8, chunks.get(0).getPageNumber());
    }

    @Test
    void mergesSameSectionAcrossPagesAndKeepsTableWithCaption() {
        ParsedDocument parsed = doc(
                new ParsedSegment("1.3 术语与缩写\n本文档使用的主要术语与缩写如表 1-1 所示。", 4, null),
                new ParsedSegment("表 1-1 术语与缩写说明\nWXML | 小程序的结构标记语言\nWXSS | 小程序的样式表语言", 5, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertEquals(1, chunks.size(), "跨页同章节的说明与表格应合并为一块");
        ChunkDraft chunk = chunks.get(0);
        assertEquals("1.3 术语与缩写", chunk.getSectionTitle());
        assertEquals(4, chunk.getPageNumber());
        assertTrue(chunk.getContent().contains("表 1-1 术语与缩写说明"));
        assertTrue(chunk.getContent().contains("WXML | 小程序的结构标记语言"));
        assertTrue(chunk.getContent().contains("WXSS | 小程序的样式表语言"));
    }

    @Test
    void splitsLongTableByRowsAndRepeatsHeader() {
        StringBuilder table = new StringBuilder("表 2-1 核心用例说明");
        for (int i = 0; i < 80; i++) {
            table.append("\n用例").append(i).append(" | 参与者").append(i)
                    .append(" | 前置条件").append(i).append(" | 基本流程").append(i);
        }
        ParsedDocument parsed = doc(new ParsedSegment("2.2 功能需求\n核心用例说明如下。\n" + table, 6, null));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertTrue(chunks.size() > 1);
        for (ChunkDraft chunk : chunks) {
            assertTrue(chunk.getContent().length() <= 1200);
            if (chunk.getContent().contains(" | ")) {
                assertTrue(chunk.getContent().contains("表 2-1 核心用例说明"), "表格续块应重复表头");
            }
        }
    }

    @Test
    void defaultChunkParametersMatchRecommendedValues() {
        ChunkingServiceImpl defaults = new ChunkingServiceImpl();

        assertEquals(600, ReflectionTestUtils.getField(defaults, "targetChars"));
        assertEquals(800, ReflectionTestUtils.getField(defaults, "maxChars"));
        assertEquals(60, ReflectionTestUtils.getField(defaults, "overlapChars"));
        assertEquals(30, ReflectionTestUtils.getField(defaults, "minChars"));
    }

    @Test
    void structuredCodeKeepsCompleteMethodsIndentationAndSectionTitle() {
        useRecommendedParameters();

        String firstMethod = "    public String login(boolean allow, String username) {\n"
                + "        if (!allow) {\n"
                + "            throw new IllegalStateException(\"访问被拒绝：\" + username);\n"
                + "        }\n"
                + "        return \"欢迎 \" + username;\n"
                + "    }";
        String secondMethod = "    public double pay(String account, double amount) {\n"
                + "        if (amount <= 0) {\n"
                + "            throw new IllegalArgumentException(\"支付金额必须大于 0\");\n"
                + "        }\n"
                + "        if (\"bad\".equals(account)) {\n"
                + "            throw new IllegalArgumentException(\"账户余额不足\");\n"
                + "        }\n"
                + "        System.out.println(\"    [业务方法] pay(\" + account + \") 执行支付\");\n"
                + "        return amount;\n"
                + "    }";
        String thirdMethod = "    public void sendMessage(String title, String content) {\n"
                + "        System.out.println(\"[业务方法] sendMessage(\" + title + \", \" + content + \") 执行发送逻辑\");\n"
                + "        if (title == null || title.isBlank()) {\n"
                + "            throw new IllegalArgumentException(\"消息标题不能为空\");\n"
                + "        }\n"
                + "        if (content != null && content.length() > 100) {\n"
                + "            System.out.println(\"[业务方法] sendMessage 内容过长，将截断后发送\");\n"
                + "        }\n"
                + "        System.out.println(\"[业务方法] sendMessage 已提交到消息队列，标题=\" + title);\n"
                + "    }";
        String code = "public class UserActionService {\n"
                + firstMethod + "\n\n" + secondMethod + "\n\n" + thirdMethod + "\n}";
        ParsedSegment codeSegment = new ParsedSegment(code, 7,
                "实验主要流程 > 4. 业务方法", 2, ParsedSegment.BLOCK_TYPE_CODE);

        List<ChunkDraft> chunks = service.chunk(doc(codeSegment));

        assertTrue(chunks.size() >= 2, "超长代码应按完整方法拆分为多块");
        StringBuilder all = new StringBuilder();
        for (ChunkDraft chunk : chunks) {
            assertEquals("实验主要流程 > 4. 业务方法", chunk.getSectionTitle());
            assertEquals(7, chunk.getPageNumber());
            assertTrue(chunk.getContent().length() <= 800,
                    "代码块超长: " + chunk.getContent().length());
            all.append(chunk.getContent()).append('\n');
        }
        String joined = all.toString();
        assertTrue(joined.contains(firstMethod), "login 方法应完整保留");
        assertTrue(joined.contains(secondMethod), "pay 方法应完整保留");
        assertTrue(joined.contains(thirdMethod), "sendMessage 方法应完整保留");
        assertTrue(joined.contains("        System.out.println(\"    [业务方法] pay("),
                "代码缩进与内部换行应保留");
    }

    @Test
    void separatesJdkAndCglibProxyCodeIntoDifferentChunks() {
        useRecommendedParameters();

        String jdkCode = "public class JdkProxyDemo {\n"
                + "    public static GreetingService createProxy(GreetingService target) {\n"
                + "        InvocationHandler handler = new InvocationHandler() {\n"
                + "            @Override\n"
                + "            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {\n"
                + "                System.out.println(\"[JDK 代理] 调用前增强：\" + method.getName());\n"
                + "                Object result = method.invoke(target, args);\n"
                + "                System.out.println(\"[JDK 代理] 调用后增强，返回：\" + result);\n"
                + "                return result;\n"
                + "            }\n"
                + "        };\n"
                + "        return (GreetingService) Proxy.newProxyInstance(target.getClass().getClassLoader(),\n"
                + "                new Class<?>[]{GreetingService.class}, handler);\n"
                + "    }\n"
                + "}";
        String cglibCode = "public class CglibProxyDemo {\n"
                + "    public static OrderManager createProxy() {\n"
                + "        Enhancer enhancer = new Enhancer();\n"
                + "        enhancer.setSuperclass(OrderManager.class);\n"
                + "        enhancer.setCallback((MethodInterceptor) (obj, method, args, proxy) -> {\n"
                + "            System.out.println(\"[CGLIB 代理] 调用前增强：\" + method.getName());\n"
                + "            Object result = proxy.invokeSuper(obj, args);\n"
                + "            System.out.println(\"[CGLIB 代理] 调用后增强\");\n"
                + "            return result;\n"
                + "        });\n"
                + "        return (OrderManager) enhancer.create();\n"
                + "    }\n"
                + "}";
        ParsedDocument parsed = doc(
                new ParsedSegment("方式一 JDK 动态代理：要求目标对象必须实现接口，运行时生成接口代理类。",
                        10, "5. 动态代理的两种实现方式", 2, ParsedSegment.BLOCK_TYPE_TEXT),
                new ParsedSegment(jdkCode, 10, "5. 动态代理的两种实现方式", 2,
                        ParsedSegment.BLOCK_TYPE_CODE),
                new ParsedSegment("方式二 CGLIB 动态代理：基于继承为目标类生成子类，不要求实现接口。",
                        10, "5. 动态代理的两种实现方式", 2, ParsedSegment.BLOCK_TYPE_TEXT),
                new ParsedSegment(cglibCode, 10, "5. 动态代理的两种实现方式", 2,
                        ParsedSegment.BLOCK_TYPE_CODE));

        List<ChunkDraft> chunks = service.chunk(parsed);
        String all = chunks.stream().map(ChunkDraft::getContent)
                .reduce("", (a, b) -> a + "\n" + b);

        assertTrue(all.contains("InvocationHandler"));
        assertTrue(all.contains("Enhancer"));
        for (ChunkDraft chunk : chunks) {
            assertEquals("5. 动态代理的两种实现方式", chunk.getSectionTitle());
            boolean hasJdk = chunk.getContent().contains("InvocationHandler")
                    || chunk.getContent().contains("JDK 动态代理");
            boolean hasCglib = chunk.getContent().contains("Enhancer")
                    || chunk.getContent().contains("CGLIB 动态代理");
            assertFalse(hasJdk && hasCglib,
                    "JDK 与 CGLIB 代理不得混入同一 Chunk: " + chunk.getContent());
        }
    }

    @Test
    void structuredTextBlocksDoNotRepeatContentAcrossParagraphBoundaries() {
        useRecommendedParameters();

        String paragraph1 = "第一段维修说明：" + "空调".repeat(160) + "【段落一结束】";
        String paragraph2 = "第二段维修说明：" + "制冷".repeat(160) + "【段落二结束】";
        String paragraph3 = "第三段维修说明：" + "电路".repeat(160) + "【段落三结束】";
        ParsedDocument parsed = doc(
                new ParsedSegment(paragraph1, 4, "2. 维修步骤", 2, ParsedSegment.BLOCK_TYPE_TEXT),
                new ParsedSegment(paragraph2, 4, "2. 维修步骤", 2, ParsedSegment.BLOCK_TYPE_TEXT),
                new ParsedSegment(paragraph3, 4, "2. 维修步骤", 2, ParsedSegment.BLOCK_TYPE_TEXT));

        List<ChunkDraft> chunks = service.chunk(parsed);

        assertTrue(chunks.size() >= 2);
        String joined = String.join("\n", chunks.stream().map(ChunkDraft::getContent).toList());
        for (String marker : List.of("【段落一结束】", "【段落二结束】", "【段落三结束】")) {
            assertEquals(1, countOccurrences(joined, marker), "段落内容不应在相邻块重复: " + marker);
        }
        for (ChunkDraft chunk : chunks) {
            assertEquals("2. 维修步骤", chunk.getSectionTitle());
            assertTrue(chunk.getContent().length() <= 800);
        }
        if (chunks.size() >= 2) {
            String previous = chunks.get(0).getContent();
            String next = chunks.get(1).getContent();
            String previousTail = previous.substring(Math.max(0, previous.length() - 20));
            assertFalse(next.startsWith(previousTail), "跨段落分块不应携带机械重叠");
        }
    }

    @Test
    void structuredTableKeepsCompleteRowsAndRepeatsHeader() {
        useRecommendedParameters();

        String header = "故障类型 | 可能原因 | 处理方式";
        StringBuilder table = new StringBuilder(header);
        for (int i = 0; i < 60; i++) {
            table.append("\n故障").append(i).append(" | 原因说明").append(i)
                    .append(" | 处理步骤").append(i);
        }
        ParsedDocument parsed = doc(
                new ParsedSegment("常见故障对照表如下，供维修人员快速定位问题。",
                        8, "3. 故障对照表", 2, ParsedSegment.BLOCK_TYPE_TEXT),
                new ParsedSegment(table.toString(), 8, "3. 故障对照表", 2,
                        ParsedSegment.BLOCK_TYPE_TABLE));

        List<ChunkDraft> chunks = service.chunk(parsed);
        List<ChunkDraft> tableChunks = chunks.stream()
                .filter(c -> c.getContent().contains(" | "))
                .toList();

        assertTrue(tableChunks.size() >= 2, "超长表格应按行拆分为多块");
        String allRows = "";
        for (ChunkDraft chunk : tableChunks) {
            assertEquals("3. 故障对照表", chunk.getSectionTitle());
            assertTrue(chunk.getContent().startsWith(header), "表格续块应重复表头");
            assertTrue(chunk.getContent().length() <= 800);
            allRows += chunk.getContent() + "\n";
        }
        for (int i = 0; i < 60; i++) {
            String row = "故障" + i + " | 原因说明" + i + " | 处理步骤" + i;
            assertEquals(1, countOccurrences(allRows, row), "表格行不应被截断或重复: " + row);
        }
    }

    private void useRecommendedParameters() {
        ReflectionTestUtils.setField(service, "targetChars", 600);
        ReflectionTestUtils.setField(service, "maxChars", 800);
        ReflectionTestUtils.setField(service, "overlapChars", 60);
        ReflectionTestUtils.setField(service, "minChars", 30);
    }

    private int countOccurrences(String text, String target) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(target, index)) >= 0) {
            count++;
            index += target.length();
        }
        return count;
    }
}
