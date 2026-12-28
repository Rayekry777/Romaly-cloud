package com.roamly.support.service.impl;

import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportAttachmentService;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.security.SupportConsumerAuthority;
import com.roamly.support.security.SupportMerchantAuthority;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceAttachmentVO;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import com.roamly.clients.platform.SupportMediaClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Base64;
import java.util.Collections;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/** 在事务外调用platform对象能力，并只在support保存附件业务元数据。 */
@Service
public class SupportAttachmentServiceImpl implements SupportAttachmentService {
    private static final Logger log = LoggerFactory.getLogger(SupportAttachmentServiceImpl.class);
    private static final long MAX_SIZE = 10L * 1024 * 1024;
    private final SupportConsumerAuthority consumerAuthority;
    private final SupportMerchantAuthority merchantAuthority;
    private final SupportAdminAuthority adminAuthority;
    private final SupportTicketRepository repository;
    private final SupportMediaClient media;
    private final IdentifierGenerator identifiers;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public SupportAttachmentServiceImpl(SupportConsumerAuthority consumerAuthority,
            SupportMerchantAuthority merchantAuthority, SupportAdminAuthority adminAuthority,
            SupportTicketRepository repository,
            SupportMediaClient media, IdentifierGenerator identifiers,
            HttpServletRequest request) {
        this.consumerAuthority = consumerAuthority;
        this.merchantAuthority = merchantAuthority;
        this.adminAuthority = adminAuthority;
        this.repository = repository;
        this.media = media;
        this.identifiers = identifiers;
        this.request = request;
    }

    /** 先写私有对象，再保存24小时临时元数据；元数据失败时补偿删除对象。 */
    @Override
    public CustomerServiceAttachmentVO upload(
            long ticketId, MultipartFile file, Actor actor) {
        ActorAccess access = requireAccessible(ticketId, actor);
        byte[] content = content(file);
        long attachmentId = identifiers.nextId(this).longValue();
        Context context = context();
        SupportMediaObjectSnapshot object;
        try {
            object = media.upload("support-upload-" + attachmentId,
                    new SupportMediaUploadCommand(Long.toString(ticketId),
                            Long.toString(attachmentId), file.getOriginalFilename(),
                            file.getContentType(), Base64.getEncoder().encodeToString(content)),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw reviewed(exception);
        }
        try {
            requireValidSnapshot(ticketId, attachmentId, object, content.length);
        } catch (SupportBusinessException exception) {
            if (object != null && expectedObjectKey(
                    ticketId, attachmentId, object.objectKey())) {
                deleteQuietly(object.objectKey(),
                        "support-upload-invalid-" + attachmentId, context);
            }
            throw exception;
        }
        try {
            repository.insertTemporaryAttachment(attachmentId, ticketId, actor.name(),
                    access.id(), object.objectKey(), object.bucketName(),
                    object.originalFilename(), object.mimeType(), object.byteSize());
        } catch (RuntimeException exception) {
            deleteQuietly(object.objectKey(), "support-upload-rollback-" + attachmentId, context);
            throw exception;
        }
        log.info("[客服附件] 已上传临时附件，ticketId={}，attachmentId={}，actor={}",
                ticketId, attachmentId, actor);
        return view(attachmentId, ticketId, null, "TEMPORARY",
                object.originalFilename(), object.mimeType(), object.byteSize(), actor);
    }

    /** 每次读取均重新校验申请人、临时上传者及绑定消息可见性。 */
    @Override
    public AttachmentContent read(long ticketId, long attachmentId, Actor actor) {
        ActorAccess access = requireAccessible(ticketId, actor);
        var attachment = requireAttachment(ticketId, attachmentId);
        if ("DELETED".equals(attachment.status())) {
            throw notFound();
        }
        if ("TEMPORARY".equals(attachment.status())
                && (!actor.name().equals(attachment.uploaderType())
                || !Long.valueOf(access.id()).equals(attachment.uploaderId()))) {
            throw notFound();
        }
        if (attachment.messageId() != null && actor != Actor.ADMIN
                && !"PUBLIC".equals(attachment.messageVisibility())) {
            throw notFound();
        }
        if (!expectedObjectKey(ticketId, attachmentId, attachment.objectKey())) {
            throw new SupportBusinessException(409, "ATTACHMENT_METADATA_INVALID", "附件记录异常，请联系管理员核对");
        }
        Context context = context();
        try {
            var object = media.content(new SupportMediaObjectCommand(attachment.objectKey()),
                    context.requestId(), context.traceparent());
            byte[] content = Base64.getDecoder().decode(object.contentBase64());
            if (content.length != attachment.byteSize() || !attachment.mimeType().equals(object.contentType())) {
                throw unavailable();
            }
            return new AttachmentContent(
                    attachment.originalFilename(), attachment.mimeType(), content);
        } catch (FeignException exception) {
            throw reviewed(exception);
        } catch (IllegalArgumentException exception) {
            throw unavailable();
        }
    }

    /** support先提交临时状态删除，再以幂等对象命令完成物理删除。 */
    @Override
    public void deleteTemporary(long ticketId, long attachmentId, Actor actor) {
        ActorAccess access = requireAccessible(ticketId, actor);
        var attachment = requireAttachment(ticketId, attachmentId);
        if (!repository.markTemporaryAttachmentDeleted(ticketId, attachmentId,
                actor.name(), access.id())) {
            throw SupportBusinessException.conflict(
                    "ATTACHMENT_NOT_TEMPORARY", "附件已绑定或无权删除");
        }
        // 持久化回收资格后由 AttachmentRecovery 领取，避免重启丢失删除任务。
        log.info("[客服附件] 已删除临时附件，ticketId={}，attachmentId={}，actor={}",
                ticketId, attachmentId, actor);
    }

    private ActorAccess requireAccessible(long ticketId, Actor actor) {
        long id = switch (actor) {
            case CONSUMER -> SupportIds.parse(consumerAuthority.require().id(), "userId");
            case MERCHANT -> SupportIds.parse(
                    merchantAuthority.require().id(), "merchantAccountId");
            case ADMIN -> SupportIds.parse(adminAuthority.requireRead().id(), "adminId");
        };
        boolean owned = switch (actor) {
            case CONSUMER -> repository.ownedByConsumer(id, ticketId);
            case MERCHANT -> repository.ownedByMerchant(id, ticketId);
            case ADMIN -> repository.exists(ticketId);
        };
        if (!owned) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return new ActorAccess(id);
    }

    private SupportTicketRepository.AttachmentRow requireAttachment(
            long ticketId, long attachmentId) {
        var attachment = repository.findAttachment(ticketId, attachmentId);
        if (attachment == null) throw notFound();
        return attachment;
    }

    private byte[] content(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw SupportBusinessException.badRequest(
                    "BUSINESS_MEDIA_INVALID_TYPE", "上传图片不能为空");
        }
        if (file.getSize() > MAX_SIZE) {
            throw new SupportBusinessException(413, "MEDIA_TOO_LARGE", "单张图片不能超过10MB");
        }
        try {
            byte[] value = file.getBytes();
            if (value.length > MAX_SIZE) {
                throw new SupportBusinessException(
                        413, "MEDIA_TOO_LARGE", "单张图片不能超过10MB");
            }
            return value;
        } catch (IOException exception) {
            throw SupportBusinessException.badRequest(
                    "BUSINESS_MEDIA_INVALID_TYPE", "图片内容无法读取");
        }
    }

    private void requireValidSnapshot(long ticketId, long attachmentId,
            SupportMediaObjectSnapshot object, long byteSize) {
        if (object == null || object.objectKey() == null
                || !expectedObjectKey(ticketId, attachmentId, object.objectKey())
                || object.bucketName() == null || object.bucketName().isBlank()
                || object.originalFilename() == null || object.originalFilename().isBlank()
                || object.mimeType() == null || object.mimeType().isBlank()
                || object.byteSize() != byteSize) {
            throw unavailable();
        }
    }

    private boolean expectedObjectKey(long ticketId, long attachmentId, String objectKey) {
        String prefix = "customer-service/" + ticketId + "/" + attachmentId + ".";
        return objectKey != null && objectKey.matches(
                java.util.regex.Pattern.quote(prefix) + "(jpg|png|webp)");
    }

    private void deleteQuietly(String objectKey, String idempotencyKey, Context context) {
        try {
            media.delete(idempotencyKey, new SupportMediaObjectCommand(objectKey),
                    context.requestId(), context.traceparent());
        } catch (RuntimeException exception) {
            log.warn("[客服附件] 私有对象删除失败，等待后续清理，failureType={}", exception.getClass().getSimpleName());
        }
    }

    private SupportBusinessException reviewed(FeignException exception) {
        String code = reviewedCode(exception);
        if ((exception.status() == 400 || exception.status() == 413)
                && (code.startsWith("BUSINESS_MEDIA_") || "MEDIA_TOO_LARGE".equals(code))) {
            return new SupportBusinessException(exception.status(), code,
                    "客服附件格式不符合要求");
        }
        log.warn("[客服附件] platform对象服务调用失败，status={}", exception.status());
        return unavailable();
    }

    private String reviewedCode(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private Context context() {
        var requestIds = Collections.list(request.getHeaders("X-Roamly-Request-Id"));
        String requestId = requestIds.size() == 1
                && requestIds.getFirst().matches("[A-Za-z0-9._:-]{1,128}")
                ? requestIds.getFirst() : UUID.randomUUID().toString();
        var traces = Collections.list(request.getHeaders("traceparent"));
        String trace = traces.size() == 1 && traces.getFirst().matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")
                ? traces.getFirst() : "00-" + UUID.randomUUID().toString().replace("-", "")
                        + "-1234567890123456-01";
        return new Context(requestId, trace);
    }

    private CustomerServiceAttachmentVO view(long id, long ticketId, Long messageId,
            String status, String filename, String mimeType, long byteSize, Actor actor) {
        String prefix = switch (actor) {
            case CONSUMER -> "/v1/users/me/customer-service/tickets/";
            case MERCHANT -> "/v1/merchant/customer-service/tickets/";
            case ADMIN -> "/v1/admin/customer-service/tickets/";
        };
        return new CustomerServiceAttachmentVO(Long.toString(id), Long.toString(ticketId),
                SupportIds.format(messageId), status, filename, mimeType, byteSize,
                prefix + ticketId + "/attachments/" + id + "/content");
    }

    private SupportBusinessException notFound() {
        return SupportBusinessException.notFound(
                "ATTACHMENT_NOT_FOUND", "客服附件不存在");
    }

    private SupportBusinessException unavailable() {
        return new SupportBusinessException(
                503, "OBJECT_STORAGE_UNAVAILABLE", "对象存储暂不可用");
    }

    private record ActorAccess(long id) {}
    private record Context(String requestId, String traceparent) {}
}
