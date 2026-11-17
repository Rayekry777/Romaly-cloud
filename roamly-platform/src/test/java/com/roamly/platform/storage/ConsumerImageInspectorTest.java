package com.roamly.platform.storage;

import com.roamly.platform.exception.BusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ConsumerImageInspectorTest {
    private final ConsumerImageInspector inspector = new ConsumerImageInspector();

    @Test
    void acceptsSmallValidPngToPreserveConsumerMediaBaseline() throws Exception {
        var image = new BufferedImage(1, 2, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);

        var result = inspector.inspect(new MockMultipartFile(
                "file", "tiny.png", "image/png", output.toByteArray()));

        assertEquals("png", result.extension());
        assertEquals("image/png", result.mimeType());
        assertEquals(1, result.width());
        assertEquals(2, result.height());
    }

    @Test
    void rejectsExtensionAndMimeMismatch() {
        var file = new MockMultipartFile("file", "photo.jpg", "image/png", new byte[]{1, 2, 3});
        BusinessException exception = assertThrows(BusinessException.class, () -> inspector.inspect(file));
        assertEquals("INVALID_IMAGE_TYPE", exception.code());
    }

    @Test
    void rejectsEmptyFileWithMonolithCode() {
        var file = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        BusinessException exception = assertThrows(BusinessException.class, () -> inspector.inspect(file));
        assertEquals("EMPTY_IMAGE", exception.code());
    }
}
