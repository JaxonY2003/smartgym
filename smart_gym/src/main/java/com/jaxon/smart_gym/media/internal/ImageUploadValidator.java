package com.jaxon.smart_gym.media.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

@Component
public class ImageUploadValidator {
    private static final long FIVE_MB = 5L * 1024 * 1024;
    private final long maxBytes;

    public ImageUploadValidator(MinioStorageProperties properties) {
        this.maxBytes = Math.min(FIVE_MB, properties.getMaxUploadSize().toBytes());
    }

    public ImageContent validate(MultipartFile file) {
        if (file == null || file.isEmpty()) throw invalid("请选择图片文件");
        if (file.getSize() > maxBytes) throw tooLarge();
        // 实际读取也做上限，不能只相信 multipart 提供的 size 或 MIME。
        try (var input = file.getInputStream()) {
            byte[] bytes = input.readNBytes(Math.toIntExact(maxBytes + 1));
            if (bytes.length > maxBytes) throw tooLarge();
            if (bytes.length == 0) throw invalid("图片内容为空");
            try (var imageInput = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(imageInput);
                if (!readers.hasNext()) throw invalid("仅支持真实的 JPEG、PNG 图片");
                var reader = readers.next();
                try {
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!format.equals("jpeg") && !format.equals("png")) throw invalid("仅支持 JPEG、PNG 图片");
                    reader.setInput(imageInput, true, true);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width <= 0 || height <= 0 || width > 6000 || height > 6000 || (long) width * height > 16_000_000) {
                        throw invalid("图片单边不能超过 6000 像素，总像素不能超过 1600 万");
                    }
                    // 尺寸通过后再完整解码，拒绝只有文件头的损坏文件。
                    var decoded = reader.read(0);
                    if (decoded == null) throw invalid("图片损坏，请重新选择");
                    decoded.flush();
                    return new ImageContent(bytes, format.equals("png") ? "image/png" : "image/jpeg",
                            format.equals("png") ? "png" : "jpg", width, height, filename(file.getOriginalFilename()));
                } finally {
                    reader.dispose();
                }
            }
        } catch (BusinessException error) {
            throw error;
        } catch (IOException | RuntimeException error) {
            throw invalid("图片无法读取或已经损坏，请重新选择");
        }
    }

    private String filename(String name) {
        if (name == null || name.isBlank()) return "image";
        String clean = name.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "");
        return clean.isBlank() ? "image" : clean.substring(0, Math.min(255, clean.length()));
    }

    private BusinessException invalid(String message) {
        return new BusinessException("IMAGE_INVALID", message, HttpStatus.UNPROCESSABLE_CONTENT);
    }
    private BusinessException tooLarge() {
        return new BusinessException("IMAGE_TOO_LARGE", "图片不能超过 5MB 或配置的上传上限", HttpStatus.PAYLOAD_TOO_LARGE);
    }
    public record ImageContent(byte[] bytes, String contentType, String extension, int width, int height, String filename) {}
}
