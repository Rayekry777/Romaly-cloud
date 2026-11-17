package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.storage.BusinessImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;

import com.roamly.api.platform.SupportMediaContentSnapshot;
import com.roamly.api.platform.SupportMediaDeleteReceipt;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import java.util.Base64;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 仅为support保存、读取和删除客服私有图片，不持有客服业务元数据。 */
@Service
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class SupportMediaObjectService {
    private final BusinessImageInspector inspector;
    private final ObjectStoragePort storage;

    public SupportMediaObjectService(BusinessImageInspector inspector, ObjectStoragePort storage) {
        this.inspector = inspector;
        this.storage = storage;
    }

    /** 校验图片并以工单和附件ID组成的确定性对象键覆盖写入。 */
    public SupportMediaObjectSnapshot upload(String caller, SupportMediaUploadCommand command) {
        requireSupport(caller);
        byte[] content;
        try {
            content = Base64.getDecoder().decode(command.contentBase64());
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("BUSINESS_MEDIA_INVALID_TYPE", "图片内容编码无效");
        }
        var image = inspector.inspect(
                command.originalFilename(), command.contentType(), content);
        String objectKey = "customer-service/" + command.ticketId() + "/"
                + command.attachmentId() + "." + image.extension();
        try {
            storage.put(objectKey, image.mimeType(), image.content());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
        return new SupportMediaObjectSnapshot(objectKey, storage.bucketName(),
                image.originalFilename(), image.mimeType(), image.content().length);
    }

    /** 读取已由support持有元数据引用的私有对象。 */
    public SupportMediaContentSnapshot content(String caller, SupportMediaObjectCommand command) {
        requireSupport(caller);
        try {
            var object = storage.get(command.objectKey());
            return new SupportMediaContentSnapshot(object.contentType(),
                    Base64.getEncoder().encodeToString(object.content()));
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
    }

    /** 幂等删除support明确指定的客服私有对象。 */
    public SupportMediaDeleteReceipt delete(String caller, SupportMediaObjectCommand command) {
        requireSupport(caller);
        try {
            storage.delete(command.objectKey());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
        return new SupportMediaDeleteReceipt(command.objectKey(), true);
    }

    private void requireSupport(String caller) {
        if (!"roamly-support".equals(caller)) {
            throw BusinessException.forbidden("SERVICE_SCOPE_DENIED", "调用服务无客服媒体权限");
        }
    }

    private BusinessException unavailable(ObjectStorageException cause) {
        return new BusinessException(
                503, "OBJECT_STORAGE_UNAVAILABLE", "对象存储暂不可用", cause);
    }
}
