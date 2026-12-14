package com.example.campusrepair.security;

import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;

/**
 * 上传文件安全校验：
 * 1) 文件名路径穿越/双扩展名检查；
 * 2) 扩展名白名单；
 * 3) 文件头魔数校验，防止把可执行文件/脚本改后缀上传。
 */
public final class FileSecurityValidator {

    private static final long MAX_FILE_SIZE = 50L * 1024 * 1024;
    private static final int MAX_NAME_LENGTH = 200;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "jpg", "jpeg", "png", "gif", "webp", "bmp",
            "pdf", "txt", "csv", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "zip", "mp3", "wav", "m4a", "ogg", "mp4", "webm", "mov", "avi"
    );

    private static final Set<String> TEXT_EXTENSIONS = Set.of("txt", "csv");

    private FileSecurityValidator() {
    }

    public static String validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw badRequest("上传文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw badRequest("单个文件不能超过 50MB");
        }
        String safeName = sanitizeFileName(file.getOriginalFilename());
        String ext = extensionOf(safeName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw badRequest("不支持的文件类型：" + ext);
        }
        try {
            byte[] head = readHead(file, 32);
            if (!magicMatches(ext, head)) {
                throw badRequest("文件内容与扩展名不匹配：" + safeName);
            }
        } catch (IOException e) {
            throw badRequest("读取上传文件失败");
        }
        return safeName;
    }

    public static String validateFileName(String originalName) {
        String safeName = sanitizeFileName(originalName);
        String ext = extensionOf(safeName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw badRequest("不支持的文件类型：" + ext);
        }
        return safeName;
    }

    /** 已有完整文件名和文件头时校验真实类型（分片合并后二次校验）。 */
    public static void validateMagic(String fileName, byte[] head) {
        String safeName = sanitizeFileName(fileName);
        String ext = extensionOf(safeName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw badRequest("不支持的文件类型：" + ext);
        }
        if (!magicMatches(ext, head)) {
            throw badRequest("文件内容与扩展名不匹配：" + safeName);
        }
    }

    public static void validateChunk(MultipartFile chunk, long maxChunkSize) {
        if (chunk == null || chunk.isEmpty()) {
            throw badRequest("分片内容不能为空");
        }
        if (chunk.getSize() > maxChunkSize) {
            throw badRequest("单分片超过大小限制");
        }
    }

    private static String sanitizeFileName(String original) {
        if (original == null || original.isBlank()) {
            throw badRequest("文件名不能为空");
        }
        String name = original.trim().replace('\\', '/');
        if (name.contains("/")) {
            name = name.substring(name.lastIndexOf('/') + 1);
        }
        if (name.contains("..") || name.contains("\0") || name.contains("\r") || name.contains("\n")
                || name.length() > MAX_NAME_LENGTH) {
            throw badRequest("文件名不合法");
        }
        // 去掉浏览器可能带上的双扩展名伪装：如 a.jsp.jpg 本身扩展名是 jpg，但若包含危险脚本后缀也拒绝
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.matches(".*\\.(jsp|jspx|php|asp|aspx|exe|bat|cmd|sh|dll|class|js|html|htm|svg)(\\..*)?$")) {
            throw badRequest("禁止上传脚本或可执行文件");
        }
        return name;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            throw badRequest("文件缺少扩展名");
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static byte[] readHead(MultipartFile file, int maxBytes) throws IOException {
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(maxBytes);
        }
    }

    private static boolean magicMatches(String ext, byte[] head) {
        if (head == null || head.length == 0) {
            return false;
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            for (byte b : head) {
                if (b == 0) {
                    return false;
                }
            }
            return true;
        }
        return switch (ext) {
            case "jpg", "jpeg" -> startsWith(head, 0xFF, 0xD8, 0xFF);
            case "png" -> startsWith(head, 0x89, 0x50, 0x4E, 0x47);
            case "gif" -> startsWithAscii(head, "GIF87a") || startsWithAscii(head, "GIF89a");
            case "bmp" -> startsWithAscii(head, "BM");
            case "webp" -> head.length >= 12 && startsWithAscii(head, "RIFF")
                    && asciiAt(head, 8, "WEBP");
            case "pdf" -> startsWithAscii(head, "%PDF");
            case "zip", "docx", "xlsx", "pptx" -> startsWith(head, 0x50, 0x4B, 0x03, 0x04)
                    || startsWith(head, 0x50, 0x4B, 0x05, 0x06);
            case "doc", "xls", "ppt" -> startsWith(head, 0xD0, 0xCF, 0x11, 0xE0);
            case "mp3" -> startsWithAscii(head, "ID3") || (head.length >= 2
                    && (head[0] & 0xFF) == 0xFF && ((head[1] & 0xE0) == 0xE0));
            case "wav" -> head.length >= 12 && startsWithAscii(head, "RIFF")
                    && asciiAt(head, 8, "WAVE");
            case "ogg" -> startsWithAscii(head, "OggS");
            case "m4a", "mp4", "mov" -> head.length >= 8 && asciiAt(head, 4, "ftyp");
            case "webm" -> startsWith(head, 0x1A, 0x45, 0xDF, 0xA3);
            case "avi" -> head.length >= 12 && startsWithAscii(head, "RIFF")
                    && asciiAt(head, 8, "AVI ");
            default -> false;
        };
    }

    private static boolean startsWith(byte[] data, int... signature) {
        if (data.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((data[i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithAscii(byte[] data, String text) {
        return asciiAt(data, 0, text);
    }

    private static boolean asciiAt(byte[] data, int offset, String text) {
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        if (data.length < offset + bytes.length) {
            return false;
        }
        for (int i = 0; i < bytes.length; i++) {
            if (data[offset + i] != bytes[i]) {
                return false;
            }
        }
        return true;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
