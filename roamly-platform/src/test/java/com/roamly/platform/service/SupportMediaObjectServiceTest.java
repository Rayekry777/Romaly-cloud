package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.storage.BusinessImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaUploadCommand;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class SupportMediaObjectServiceTest {
    @Test
    void storesReadsAndDeletesValidatedPrivateImageWithDeterministicKey() throws Exception {
        var storage = new MemoryStorage();
        var service = new SupportMediaObjectService(new BusinessImageInspector(), storage);
        byte[] image = png();
        var uploaded = service.upload("roamly-support", new SupportMediaUploadCommand(
                "71", "19", "../evidence.png", "image/png",
                Base64.getEncoder().encodeToString(image)));

        assertEquals("customer-service/71/19.png", uploaded.objectKey());
        assertEquals("roamly-private", uploaded.bucketName());
        assertEquals("evidence.png", uploaded.originalFilename());
        assertEquals("image/png", uploaded.mimeType());
        assertEquals(image.length, uploaded.byteSize());
        assertEquals(Base64.getEncoder().encodeToString(image), service.content(
                "roamly-support", new SupportMediaObjectCommand(uploaded.objectKey())).contentBase64());

        var deleted = service.delete(
                "roamly-support", new SupportMediaObjectCommand(uploaded.objectKey()));
        assertTrue(deleted.deleted());
        assertFalse(storage.objects.containsKey(uploaded.objectKey()));
    }

    @Test
    void rejectsWrongCallerAndInvalidBodyBeforeStorage() {
        var storage = new MemoryStorage();
        var service = new SupportMediaObjectService(new BusinessImageInspector(), storage);
        var command = new SupportMediaUploadCommand(
                "71", "19", "evidence.png", "image/png", "not-base64!");

        assertEquals("SERVICE_SCOPE_DENIED", assertThrows(BusinessException.class,
                () -> service.upload("roamly-merchant", command)).code());
        assertEquals("BUSINESS_MEDIA_INVALID_TYPE", assertThrows(BusinessException.class,
                () -> service.upload("roamly-support", command)).code());
        assertTrue(storage.objects.isEmpty());
    }

    private byte[] png() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }

    private static final class MemoryStorage implements ObjectStoragePort {
        private final Map<String, StoredObject> objects = new HashMap<>();
        @Override public String bucketName() { return "roamly-private"; }
        @Override public void put(String objectKey, String contentType, byte[] content) {
            objects.put(objectKey, new StoredObject(content, contentType));
        }
        @Override public StoredObject get(String objectKey) {
            StoredObject value = objects.get(objectKey);
            if (value == null) throw new ObjectStorageException("missing", null);
            return value;
        }
        @Override public void delete(String objectKey) { objects.remove(objectKey); }
    }
}
