package com.roamly.platform.storage;

import com.roamly.platform.exception.BusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class BusinessImageInspectorTest {
    private final BusinessImageInspector inspector = new BusinessImageInspector();

    @Test
    void acceptsSignatureMatchedPngAtFrozenMinimumDimensions() throws Exception {
        var image = new BufferedImage(320, 321, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);

        var metadata = inspector.inspect(
                new MockMultipartFile("file", "safe.png", "image/png", output.toByteArray()));

        assertEquals("safe.png", metadata.originalFilename());
        assertEquals("image/png", metadata.mimeType());
        assertEquals(320, metadata.width());
        assertEquals(321, metadata.height());
    }

    @Test
    void rejectsMimeExtensionMismatchAndSmallImages() throws Exception {
        var image = new BufferedImage(319, 320, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);

        var mismatch = assertThrows(BusinessException.class, () -> inspector.inspect(
                new MockMultipartFile("file", "unsafe.jpg", "image/png", output.toByteArray())));
        var small = assertThrows(BusinessException.class, () -> inspector.inspect(
                new MockMultipartFile("file", "small.png", "image/png", output.toByteArray())));

        assertEquals("BUSINESS_MEDIA_INVALID_TYPE", mismatch.code());
        assertEquals("BUSINESS_MEDIA_INVALID_DIMENSIONS", small.code());
    }
}
