package com.example.campusrepair.service.impl;

import com.example.campusrepair.exception.DocumentParseException;
import com.example.campusrepair.service.PdfPageOcrService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
public class TesseractPdfPageOcrService implements PdfPageOcrService {

    private static final int MAX_OCR_OUTPUT_BYTES = 1024 * 1024;
    private static final int MAX_ERROR_OUTPUT_BYTES = 16 * 1024;

    @Value("${app.ocr.tesseract-command:tesseract}")
    private String tesseractCommand;

    @Value("${app.ocr.language:chi_sim+eng}")
    private String language;

    @Value("${app.ocr.dpi:200}")
    private int dpi;

    @Value("${app.ocr.page-timeout-seconds:60}")
    private long pageTimeoutSeconds;

    private volatile Boolean available;

    @Override
    public boolean isAvailable() {
        Boolean cached = available;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (available != null) {
                return available;
            }
            if (tesseractCommand == null || tesseractCommand.isBlank()) {
                available = false;
                return false;
            }
            Process process = null;
            try {
                process = new ProcessBuilder(tesseractCommand, "--version")
                        .redirectErrorStream(true).start();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    available = false;
                } else {
                    process.getInputStream().transferTo(OutputStream.nullOutputStream());
                    available = process.exitValue() == 0;
                }
            } catch (IOException e) {
                available = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                available = false;
            } finally {
                if (process != null && process.isAlive()) {
                    process.destroyForcibly();
                }
            }
            if (!available) {
                log.warn("Tesseract OCR is unavailable; scanned PDF pages cannot be recognized");
            }
            return available;
        }
    }

    @Override
    public String recognize(org.apache.pdfbox.pdmodel.PDDocument document, int zeroBasedPageIndex) {
        if (document == null || zeroBasedPageIndex < 0 || zeroBasedPageIndex >= document.getNumberOfPages()) {
            throw new IllegalArgumentException("Invalid PDF page for OCR");
        }
        if (tesseractCommand == null || tesseractCommand.isBlank()) {
            throw scannedFailure("未配置 Tesseract 命令");
        }
        if (dpi < 100 || dpi > 300) {
            throw new IllegalStateException("app.ocr.dpi must be between 100 and 300");
        }
        if (pageTimeoutSeconds < 1 || pageTimeoutSeconds > 300) {
            throw new IllegalStateException("app.ocr.page-timeout-seconds must be between 1 and 300");
        }
        PDRectangle pageBounds = document.getPage(zeroBasedPageIndex).getCropBox();
        double renderedPixels = pageBounds.getWidth() * dpi / 72.0
                * pageBounds.getHeight() * dpi / 72.0;
        if (renderedPixels > 40_000_000) {
            throw scannedFailure("PDF 页面尺寸超过 OCR 图像处理上限");
        }

        Process process;
        try {
            process = new ProcessBuilder(tesseractCommand, "stdin", "stdout",
                    "-l", language, "--psm", "3").start();
        } catch (IOException e) {
            throw scannedFailure("无法启动 Tesseract，请检查 app.ocr.tesseract-command 和 OCR 安装");
        }

        CompletableFuture<CapturedOutput> stdout =
                CompletableFuture.supplyAsync(() -> capture(process.getInputStream(), MAX_OCR_OUTPUT_BYTES));
        CompletableFuture<CapturedOutput> stderr =
                CompletableFuture.supplyAsync(() -> capture(process.getErrorStream(), MAX_ERROR_OUTPUT_BYTES));
        try {
            try (OutputStream input = process.getOutputStream()) {
                if (!ImageIO.write(new PDFRenderer(document)
                        .renderImageWithDPI(zeroBasedPageIndex, dpi), "png", input)) {
                    throw new IOException("PNG encoder is unavailable");
                }
            }
            if (!process.waitFor(pageTimeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw scannedFailure("Tesseract 页面识别超时");
            }
            CapturedOutput recognized = stdout.get(5, TimeUnit.SECONDS);
            CapturedOutput errors = stderr.get(5, TimeUnit.SECONDS);
            if (recognized.truncated()) {
                throw scannedFailure("OCR 输出超过单页限制");
            }
            if (process.exitValue() != 0) {
                String detail = new String(errors.bytes(), StandardCharsets.UTF_8).strip();
                throw scannedFailure("Tesseract 识别失败" + (detail.isEmpty() ? "" : "：" + detail));
            }
            return new String(recognized.bytes(), StandardCharsets.UTF_8).strip();
        } catch (DocumentParseException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new DocumentParseException(DocumentParseException.CODE_SCANNED,
                    "OCR 页面处理已中断", e);
        } catch (Exception e) {
            process.destroyForcibly();
            throw new DocumentParseException(DocumentParseException.CODE_SCANNED,
                    "OCR 页面处理失败：" + e.getMessage(), e);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private CapturedOutput capture(InputStream stream, int maxBytes) {
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            boolean truncated = false;
            int count;
            while ((count = input.read(buffer)) != -1) {
                int remaining = maxBytes - total;
                if (remaining > 0) {
                    int accepted = Math.min(count, remaining);
                    output.write(buffer, 0, accepted);
                    total += accepted;
                }
                if (count > remaining) {
                    truncated = true;
                }
            }
            return new CapturedOutput(output.toByteArray(), truncated);
        } catch (IOException e) {
            throw new IllegalStateException("读取 Tesseract 输出失败", e);
        }
    }

    private DocumentParseException scannedFailure(String message) {
        return new DocumentParseException(DocumentParseException.CODE_SCANNED, message);
    }

    private record CapturedOutput(byte[] bytes, boolean truncated) {
    }
}
