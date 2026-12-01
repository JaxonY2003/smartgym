package com.jaxon.smart_gym.media.internal;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

class ImageUploadValidatorTests {
    final ImageUploadValidator validator = new ImageUploadValidator(new MinioStorageProperties());
    @Test void identifiesRealContentInsteadOfClientMimeAndStripsPathFromFilename() throws Exception {
        var result = validator.validate(image("png", "../../器械.png", "text/plain", 32, 24));
        assertEquals("image/png", result.contentType());
        assertEquals("器械.png", result.filename());
        var jpeg = validator.validate(image("jpg", "dumbbell.jpg", "application/octet-stream", 20, 10));
        assertEquals("image/jpeg", jpeg.contentType());
    }
    @Test void rejectsEmptyAndForgedPng() {
        assertThrows(BusinessException.class, () -> validator.validate(new MockMultipartFile("file", new byte[0])));
        assertEquals("IMAGE_INVALID", assertThrows(BusinessException.class, () -> validator.validate(
                new MockMultipartFile("file", "fake.png", "image/png", "<script>bad</script>".getBytes()))).getCode());
    }
    @Test void rejectsOtherFormatsAndDamagedImages() throws Exception {
        assertThrows(BusinessException.class, () -> validator.validate(image("gif", "bad.png", "image/png", 16, 16)));
        var full = image("png", "bad.png", "image/png", 32, 32).getBytes();
        assertThrows(BusinessException.class, () -> validator.validate(new MockMultipartFile("file", "bad.png", "image/png", java.util.Arrays.copyOf(full, 40))));
    }
    @Test void rejectsOversizedFile() {
        assertEquals("IMAGE_TOO_LARGE", assertThrows(BusinessException.class, () -> validator.validate(
                new MockMultipartFile("file", "large.png", "image/png", new byte[5 * 1024 * 1024 + 1]))).getCode());
    }
    @Test void rejectsPixelAndDimensionOverflowBeforeDecoding() throws Exception {
        assertThrows(BusinessException.class, () -> validator.validate(image("png", "wide.png", "image/png", 6001, 1)));
        assertThrows(BusinessException.class, () -> validator.validate(image("png", "many.png", "image/png", 4001, 4000)));
    }
    private MockMultipartFile image(String format, String name, String type, int width, int height) throws Exception {
        var output = new ByteArrayOutputStream();
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, format, output); image.flush();
        return new MockMultipartFile("file", name, type, output.toByteArray());
    }
}
