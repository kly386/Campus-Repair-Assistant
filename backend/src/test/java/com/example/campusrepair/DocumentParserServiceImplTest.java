package com.example.campusrepair;

import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.dto.ParsedSegment;
import com.example.campusrepair.exception.DocumentParseException;
import com.example.campusrepair.service.PdfPageOcrService;
import com.example.campusrepair.service.impl.DocumentParserServiceImpl;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 3 步：文档解析单测（PDF 页码 / DOCX 章节 / TXT编码 / 扫描件识别）。
 */
class DocumentParserServiceImplTest {

    private final DocumentParserServiceImpl service = new DocumentParserServiceImpl();

    private byte[] pdf(String... pageTexts) throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = PDType1Font.HELVETICA;
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                if (!text.isEmpty()) {
                    try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                        cs.beginText();
                        cs.setFont(font, 12);
                        cs.newLineAtOffset(60, 720);
                        cs.showText(text);
                        cs.endText();
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private byte[] docx(List<String[]> blocks) throws Exception {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String[] block : blocks) {
                XWPFParagraph paragraph = document.createParagraph();
                if ("H".equals(block[0])) {
                    paragraph.setStyle("Heading1");
                }
                paragraph.createRun().setText(block[1]);
            }
            document.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void parsesPdfPageByPage() throws Exception {
        byte[] content = pdf(
                "Air conditioner does not cool. Check the filter first.",
                "If the filter is clean, check refrigerant pressure and compressor.");

        ParsedDocument parsed = service.parse(content, "空调维修手册.pdf");

        assertEquals(2, parsed.getPageCount());
        assertEquals(2, parsed.getSegments().size());
        assertEquals(1, parsed.getSegments().get(0).getPageNumber());
        assertEquals(2, parsed.getSegments().get(1).getPageNumber());
        assertTrue(parsed.getSegments().get(0).getText().contains("Check the filter"));
        assertEquals("pdfbox", parsed.getParser());
        assertTrue(parsed.getCharCount() > 20);
    }

    @Test
    void parsesDocxWithSectionTitles() throws Exception {
        byte[] content = docx(List.of(
                new String[]{"H", "第一章 空调维修"},
                new String[]{"P", "空调不制冷时，先检查滤网是否堵塞。"},
                new String[]{"P", "再检查制冷剂压力是否正常。"},
                new String[]{"H", "第二章 电路故障"},
                new String[]{"P", "跳闸时先断开电源，再检查线路是否短路。"}));

        ParsedDocument parsed = service.parse(content, "维修手册.docx");

        assertEquals(3, parsed.getSegments().size());
        ParsedSegment first = parsed.getSegments().get(0);
        assertEquals("第一章 空调维修", first.getSectionTitle());
        assertEquals(ParsedSegment.BLOCK_TYPE_TEXT, first.getBlockType());
        assertTrue(first.getText().contains("滤网"));
        assertNull(first.getPageNumber());
        assertEquals("第一章 空调维修", parsed.getSegments().get(1).getSectionTitle());
        assertTrue(parsed.getSegments().get(1).getText().contains("制冷剂压力"));
        assertEquals("第二章 电路故障", parsed.getSegments().get(2).getSectionTitle());
        assertTrue(parsed.getSegments().get(2).getText().contains("跳闸"));
        assertEquals("poi", parsed.getParser());
    }

    @Test
    void parsesDocxTablesAsRows() throws Exception {
        byte[] content;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph intro = document.createParagraph();
            intro.createRun().setText("常见故障对照表如下，供维修人员快速定位问题。");
            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("故障");
            table.getRow(0).getCell(1).setText("处理");
            table.getRow(1).getCell(0).setText("不制冷");
            table.getRow(1).getCell(1).setText("检查滤网");
            document.write(out);
            content = out.toByteArray();
        }

        ParsedDocument parsed = service.parse(content, "对照表.docx");

        assertEquals(2, parsed.getSegments().size());
        assertEquals(ParsedSegment.BLOCK_TYPE_TEXT, parsed.getSegments().get(0).getBlockType());
        ParsedSegment tableSegment = parsed.getSegments().get(1);
        assertEquals(ParsedSegment.BLOCK_TYPE_TABLE, tableSegment.getBlockType());
        String text = tableSegment.getText();
        assertTrue(text.contains("故障 | 处理"));
        assertTrue(text.contains("不制冷 | 检查滤网"));
    }

    @Test
    void parsesDocxManualHeadingsCodeAndFiltersCover() throws Exception {
        byte[] content;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph cover = document.createParagraph();
            cover.createRun().setText("实验编号：04 四川师大 Java高级开发技术 实验报告");
            XWPFParagraph author = document.createParagraph();
            author.createRun().setText("姓名：张三  学号：2024110529  指导教师：李四  实验成绩:");
            XWPFParagraph title = document.createParagraph();
            XWPFRun titleRun = title.createRun();
            titleRun.setBold(true);
            titleRun.setText("实验 04 Spring Boot AOP 实验");

            XWPFParagraph purpose = document.createParagraph();
            purpose.createRun().setText("实验目的及要求");
            XWPFParagraph purposeBody = document.createParagraph();
            purposeBody.createRun().setText("（1）理解 Spring AOP 概念。");

            XWPFParagraph flow = document.createParagraph();
            flow.createRun().setText("实验主要流程、基本操作或核心代码、算法片段（该部分如不够填写，请另加附页）");
            XWPFParagraph numbered = document.createParagraph();
            XWPFRun numberedRun = numbered.createRun();
            numberedRun.setBold(true);
            numberedRun.setText("1. AOP 概念与工程准备");
            XWPFParagraph intro = document.createParagraph();
            intro.createRun().setText("下面给出核心切面代码：");
            for (String codeLine : List.of("@Aspect", "public class Demo {",
                    "    public void run() {", "        System.out.println(\"hi\");", "    }", "}")) {
                XWPFParagraph code = document.createParagraph();
                XWPFRun run = code.createRun();
                run.setFontFamily("Consolas");
                run.setText(codeLine);
            }
            XWPFParagraph result = document.createParagraph();
            XWPFRun resultRun = result.createRun();
            resultRun.setBold(true);
            resultRun.setText("1. 运行结果");
            XWPFParagraph resultBody = document.createParagraph();
            resultBody.createRun().setText("控制台输出正常。");
            XWPFParagraph note = document.createParagraph();
            note.createRun().setText("注：实验成绩等级分为（90－100分）优，（80－89分）良。");
            document.write(out);
            content = out.toByteArray();
        }

        ParsedDocument parsed = service.parse(content, "实验报告.docx");

        String allText = parsed.getSegments().stream()
                .map(ParsedSegment::getText).reduce("", (a, b) -> a + "\n" + b);
        assertFalse(allText.contains("实验编号"));
        assertFalse(allText.contains("学号"));
        assertFalse(allText.contains("实验成绩等级"));
        assertTrue(allText.contains("理解 Spring AOP 概念"));
        assertTrue(allText.contains("下面给出核心切面代码"));
        assertTrue(allText.contains("控制台输出正常"));
        assertTrue(parsed.getSegments().stream().allMatch(s -> s.getPageNumber() == null));

        ParsedSegment codeSegment = parsed.getSegments().stream()
                .filter(s -> ParsedSegment.BLOCK_TYPE_CODE.equals(s.getBlockType()))
                .findFirst().orElseThrow();
        assertEquals("实验主要流程、基本操作或核心代码、算法片段 > 1. AOP 概念与工程准备",
                codeSegment.getSectionTitle());
        assertTrue(codeSegment.getText().contains("@Aspect\npublic class Demo {"));
        assertTrue(codeSegment.getText().contains("    public void run() {"));
        ParsedSegment resultSegment = parsed.getSegments().stream()
                .filter(s -> s.getText().contains("控制台输出正常"))
                .findFirst().orElseThrow();
        assertEquals("实验主要流程、基本操作或核心代码、算法片段 > 1. 运行结果",
                resultSegment.getSectionTitle());
        assertFalse(parsed.getSegments().stream().anyMatch(s -> s.getText().equals("1. AOP 概念与工程准备")));
        assertFalse(parsed.getSegments().stream().anyMatch(s -> s.getText().equals("1. 运行结果")));
    }

    @Test
    void parsesUtf8Txt() {
        String body = "宿舍空调不制冷时，先检查滤网是否堵塞，再确认电源与遥控器设置，"
                + "最后检查制冷剂压力，必要时联系维修人员上门处理。";

        ParsedDocument parsed = service.parse(body.getBytes(StandardCharsets.UTF_8), "说明.txt");

        assertEquals(1, parsed.getSegments().size());
        assertTrue(parsed.getSegments().get(0).getText().contains("制冷剂压力"));
        assertNull(parsed.getSegments().get(0).getSectionTitle());
        assertEquals("tika", parsed.getParser());
    }

    @Test
    void normalizesBlankLinesAndControlChars() {
        String body = "第一段内容，介绍空调常见故障的判断方法。\r\n\r\n\r\n"
                + "第二段内容，介绍滤网清洗和安全注意事项。\u0007";

        ParsedDocument parsed = service.parse(body.getBytes(StandardCharsets.UTF_8), "note.txt");

        String text = parsed.getSegments().get(0).getText();
        assertTrue(text.contains("第一段内容"));
        assertTrue(text.contains("\n\n第二段内容"));
        assertFalse(text.contains("\r"));
        assertFalse(text.contains("\u0007"));
    }

    @Test
    void detectsScannedPdfWithoutText() throws Exception {
        byte[] content = pdf("", "");

        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> service.parse(content, "扫描件.pdf"));

        assertTrue(ex.isScanned());
    }

    @Test
    void ocrFallbackRunsOnlyForPagesWithoutExtractableText() throws Exception {
        byte[] content = pdf(
                "This page already contains enough searchable text for extraction.",
                "");
        AtomicInteger ocrCalls = new AtomicInteger();
        DocumentParserServiceImpl parser = new DocumentParserServiceImpl();
        parser.setPdfPageOcrService((document, pageIndex) -> {
            assertEquals(1, pageIndex);
            ocrCalls.incrementAndGet();
            return "扫描页识别出的维修内容：检查电源和保险丝。";
        });

        ParsedDocument parsed = parser.parse(content, "混合扫描.pdf");

        assertEquals(1, ocrCalls.get());
        assertEquals("pdfbox+tesseract", parsed.getParser());
        assertEquals(2, parsed.getSegments().size());
        assertEquals(1, parsed.getSegments().get(0).getPageNumber());
        assertEquals(2, parsed.getSegments().get(1).getPageNumber());
        assertTrue(parsed.getSegments().get(1).getText().contains("检查电源"));
    }

    @Test
    void ocrFallbackParsesImageOnlyPdfAndKeepsPageNumber() throws Exception {
        DocumentParserServiceImpl parser = new DocumentParserServiceImpl();
        PdfPageOcrService ocr = (document, pageIndex) -> "扫描版维修手册识别文本，检查电源、保险丝和设备接线。";
        parser.setPdfPageOcrService(ocr);

        ParsedDocument parsed = parser.parse(pdf(""), "扫描版.pdf");

        assertEquals(1, parsed.getSegments().size());
        assertEquals(1, parsed.getSegments().get(0).getPageNumber());
        assertEquals("pdfbox+tesseract", parsed.getParser());
    }

    @Test
    void rejectsShortOrEmptyText() {
        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> service.parse("短".getBytes(StandardCharsets.UTF_8), "short.txt"));

        assertTrue(ex.isScanned());
    }

    @Test
    void rejectsUnsupportedExtension() {
        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> service.parse("content".getBytes(StandardCharsets.UTF_8), "a.doc"));

        assertFalse(ex.isScanned());
        assertTrue(ex.getMessage().contains("不支持"));
    }

    @Test
    void rejectsEmptyContent() {
        assertThrows(DocumentParseException.class, () -> service.parse(new byte[0], "a.txt"));
        assertThrows(DocumentParseException.class, () -> service.parse(null, "a.txt"));
    }

    @Test
    void rejectsCorruptPdf() {
        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> service.parse("not a real pdf".getBytes(StandardCharsets.UTF_8), "broken.pdf"));

        assertFalse(ex.isScanned());
    }
}
