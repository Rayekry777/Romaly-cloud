package com.roamly.platform.storage;

import com.roamly.platform.exception.BusinessException;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** 按单体规则校验消费者图片，不附加经营媒体的最小尺寸限制。 */
@Component
public class ConsumerImageInspector {
    private static final long MAX_SIZE = 10L * 1024 * 1024;
    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Map<String, String> EXTENSIONS =
            Map.of("jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png", "webp", "image/webp");

    /** 读取一次上传内容并返回实际MIME、尺寸和规范扩展名。 */
    public ImageMetadata inspect(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest("EMPTY_IMAGE", "上传文件不能为空");
        }
        if (file.getSize() > MAX_SIZE) {
            throw new BusinessException(413, "MEDIA_TOO_LARGE", "单张图片不能超过10MB");
        }
        try {
            byte[] content = file.getBytes();
            if (content.length > MAX_SIZE) {
                throw new BusinessException(413, "MEDIA_TOO_LARGE", "单张图片不能超过10MB");
            }
            String name = Objects.requireNonNullElse(file.getOriginalFilename(), "");
            int dot = name.lastIndexOf('.');
            String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = file.getContentType();
            if (!EXTENSIONS.containsKey(extension) || !TYPES.contains(mime)
                    || !EXTENSIONS.get(extension).equals(mime)) {
                throw BusinessException.badRequest("INVALID_IMAGE_TYPE",
                        "仅支持内容与扩展名一致的 JPEG、PNG、WebP 图片");
            }
            Dimensions dimensions = dimensions(mime, content);
            return new ImageMetadata("jpeg".equals(extension) ? "jpg" : extension, mime, content,
                    dimensions.width(), dimensions.height());
        } catch (IOException exception) {
            throw BusinessException.badRequest("INVALID_IMAGE_CONTENT", "图片内容无法读取");
        }
    }

    private Dimensions dimensions(String mime, byte[] content) {
        if ("image/webp".equals(mime)) return webp(content);
        boolean signature = "image/jpeg".equals(mime)
                ? content.length >= 3 && unsigned(content[0]) == 0xff
                    && unsigned(content[1]) == 0xd8 && unsigned(content[2]) == 0xff
                : content.length >= 8 && unsigned(content[0]) == 0x89 && content[1] == 'P'
                    && content[2] == 'N' && content[3] == 'G' && unsigned(content[4]) == 0x0d
                    && unsigned(content[5]) == 0x0a && unsigned(content[6]) == 0x1a
                    && unsigned(content[7]) == 0x0a;
        if (!signature) throw BusinessException.badRequest("INVALID_IMAGE_CONTENT", "图片内容格式无效");
        try {
            BufferedImage image = javax.imageio.ImageIO.read(new ByteArrayInputStream(content));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) throw new IOException();
            return new Dimensions(image.getWidth(), image.getHeight());
        } catch (IOException exception) {
            throw BusinessException.badRequest("INVALID_IMAGE_CONTENT", "图片内容无法解码");
        }
    }

    private Dimensions webp(byte[] content) {
        if (content.length < 30 || content[0] != 'R' || content[1] != 'I' || content[2] != 'F'
                || content[3] != 'F' || content[8] != 'W' || content[9] != 'E'
                || content[10] != 'B' || content[11] != 'P') {
            throw BusinessException.badRequest("INVALID_IMAGE_CONTENT", "WebP图片内容格式无效");
        }
        String chunk = new String(content, 12, 4, StandardCharsets.US_ASCII);
        return switch (chunk) {
            case "VP8X" -> new Dimensions(1 + le24(content, 24), 1 + le24(content, 27));
            case "VP8L" -> {
                if (unsigned(content[20]) != 0x2f) throw invalidWebp();
                yield new Dimensions(1 + unsigned(content[21]) + ((unsigned(content[22]) & 0x3f) << 8),
                        1 + ((unsigned(content[22]) & 0xc0) >> 6) + (unsigned(content[23]) << 2)
                                + ((unsigned(content[24]) & 0x0f) << 10));
            }
            case "VP8 " -> {
                if (unsigned(content[23]) != 0x9d || unsigned(content[24]) != 0x01
                        || unsigned(content[25]) != 0x2a) throw invalidWebp();
                yield new Dimensions((unsigned(content[26]) | unsigned(content[27]) << 8) & 0x3fff,
                        (unsigned(content[28]) | unsigned(content[29]) << 8) & 0x3fff);
            }
            default -> throw invalidWebp();
        };
    }

    private BusinessException invalidWebp() {
        return BusinessException.badRequest("INVALID_IMAGE_CONTENT", "WebP图片内容格式无效");
    }
    private int le24(byte[] bytes, int offset) {
        return unsigned(bytes[offset]) | unsigned(bytes[offset + 1]) << 8 | unsigned(bytes[offset + 2]) << 16;
    }
    private int unsigned(byte value) { return value & 0xff; }

    public record ImageMetadata(String extension, String mimeType, byte[] content, int width, int height) {
        public ImageMetadata { content = content.clone(); }
        @Override public byte[] content() { return content.clone(); }
    }
    private record Dimensions(int width, int height) {}
}
