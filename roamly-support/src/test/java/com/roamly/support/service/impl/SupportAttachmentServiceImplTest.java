package com.roamly.support.service.impl;

import com.roamly.support.service.SupportAttachmentService;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.security.SupportConsumerAuthority;
import com.roamly.support.security.SupportMerchantAuthority;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.SupportMediaContentSnapshot;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import com.roamly.clients.platform.SupportMediaClient;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** 验证客服附件对象补偿、可见性和临时状态边界。 */
class SupportAttachmentServiceImplTest {
    private static final byte[] PNG = new byte[] {1, 2, 3, 4};
    private SupportConsumerAuthority consumers;
    private SupportMerchantAuthority merchants;
    private SupportAdminAuthority admins;
    private SupportTicketRepository repository;
    private SupportMediaClient media;
    private IdentifierGenerator identifiers;
    private SupportAttachmentServiceImpl service;

    @BeforeEach
    void setUp() {
        consumers = mock(SupportConsumerAuthority.class);
        merchants = mock(SupportMerchantAuthority.class);
        admins = mock(SupportAdminAuthority.class);
        repository = mock(SupportTicketRepository.class);
        media = mock(SupportMediaClient.class);
        identifiers = mock(IdentifierGenerator.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeaders(anyString())).thenAnswer(
                ignored -> Collections.emptyEnumeration());
        when(consumers.require()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(merchants.require()).thenReturn(new MerchantAuthority(
                "17", "OWNER", "ACTIVE", "27", List.of("SHOP_MANAGE"),
                "负责人", "测试门店", null, "ACTIVE"));
        when(admins.requireRead()).thenReturn(new com.roamly.api.identity.AdminAuthority(
                "29", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_READ")));
        service = new SupportAttachmentServiceImpl(consumers, merchants, admins, repository,
                media, identifiers, request);
    }

    @Test
    void uploadsObjectBeforeSavingTemporaryConsumerMetadata() {
        when(repository.ownedByConsumer(7L, 71L)).thenReturn(true);
        when(identifiers.nextId(service)).thenReturn(19L);
        var object = object();
        when(media.upload(eq("support-upload-19"), any(SupportMediaUploadCommand.class),
                anyString(), anyString())).thenReturn(object);

        var result = service.upload(71L, file(), SupportAttachmentService.Actor.CONSUMER);

        assertEquals("19", result.id());
        assertEquals("TEMPORARY", result.status());
        assertEquals("/v1/users/me/customer-service/tickets/71/attachments/19/content",
                result.contentPath());
        verify(repository).insertTemporaryAttachment(19L, 71L, "CONSUMER", 7L,
                object.objectKey(), object.bucketName(), object.originalFilename(),
                object.mimeType(), object.byteSize());
    }

    @Test
    void compensatesObjectWhenMetadataInsertFails() {
        when(repository.ownedByConsumer(7L, 71L)).thenReturn(true);
        when(identifiers.nextId(service)).thenReturn(19L);
        when(media.upload(eq("support-upload-19"), any(), anyString(), anyString()))
                .thenReturn(object());
        org.mockito.Mockito.doThrow(new IllegalStateException("db failed"))
                .when(repository).insertTemporaryAttachment(
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong(), anyString(),
                        org.mockito.ArgumentMatchers.anyLong(), anyString(), anyString(),
                        anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong());

        assertThrows(IllegalStateException.class, () -> service.upload(
                71L, file(), SupportAttachmentService.Actor.CONSUMER));

        verify(media).delete(eq("support-upload-rollback-19"),
                eq(new SupportMediaObjectCommand("customer-service/71/19.png")),
                anyString(), anyString());
    }

    @Test
    void compensatesSafeObjectWhenPlatformSnapshotMetadataIsInvalid() {
        when(repository.ownedByConsumer(7L, 71L)).thenReturn(true);
        when(identifiers.nextId(service)).thenReturn(19L);
        when(media.upload(eq("support-upload-19"), any(), anyString(), anyString()))
                .thenReturn(new SupportMediaObjectSnapshot(
                        "customer-service/71/19.png", "", "evidence.png",
                        "image/png", PNG.length));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.upload(71L, file(), SupportAttachmentService.Actor.CONSUMER));

        assertEquals(503, error.status());
        verify(media).delete(eq("support-upload-invalid-19"),
                eq(new SupportMediaObjectCommand("customer-service/71/19.png")),
                anyString(), anyString());
        verify(repository, never()).insertTemporaryAttachment(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(), anyString(),
                org.mockito.ArgumentMatchers.anyLong(), anyString(), anyString(),
                anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void hidesTemporaryAttachmentFromAnotherUploader() {
        when(repository.ownedByConsumer(7L, 71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                null, "TEMPORARY", "MERCHANT", 17L, null));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.read(71L, 19L, SupportAttachmentService.Actor.CONSUMER));

        assertEquals(404, error.status());
        assertEquals("ATTACHMENT_NOT_FOUND", error.code());
        verify(media, never()).content(any(), anyString(), anyString());
    }

    @Test
    void hidesAttachmentBoundToInternalMessage() {
        when(repository.ownedByMerchant(17L, 71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                31L, "BOUND", "CONSUMER", 7L, "INTERNAL"));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.read(71L, 19L, SupportAttachmentService.Actor.MERCHANT));

        assertEquals(404, error.status());
        verify(media, never()).content(any(), anyString(), anyString());
    }

    @Test
    void readsBoundPublicAttachmentForMerchant() {
        when(repository.ownedByMerchant(17L, 71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                31L, "BOUND", "CONSUMER", 7L, "PUBLIC"));
        when(media.content(eq(new SupportMediaObjectCommand(
                "customer-service/71/19.png")), anyString(), anyString()))
                .thenReturn(new SupportMediaContentSnapshot(
                        "image/png", Base64.getEncoder().encodeToString(PNG)));

        var result = service.read(71L, 19L, SupportAttachmentService.Actor.MERCHANT);

        assertEquals("evidence.png", result.filename());
        assertEquals("image/png", result.mimeType());
        assertArrayEquals(PNG, result.content());
    }

    @Test
    void deletesOnlyOwnTemporaryAttachment() {
        when(repository.ownedByMerchant(17L, 71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                null, "TEMPORARY", "MERCHANT", 17L, null));
        when(repository.markTemporaryAttachmentDeleted(
                71L, 19L, "MERCHANT", 17L)).thenReturn(true);

        service.deleteTemporary(71L, 19L, SupportAttachmentService.Actor.MERCHANT);

        verify(media).delete(eq("support-delete-19"),
                eq(new SupportMediaObjectCommand("customer-service/71/19.png")),
                anyString(), anyString());
    }

    @Test
    void rejectsDeletingBoundAttachment() {
        when(repository.ownedByConsumer(7L, 71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                31L, "BOUND", "CONSUMER", 7L, "PUBLIC"));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.deleteTemporary(
                        71L, 19L, SupportAttachmentService.Actor.CONSUMER));

        assertEquals(409, error.status());
        assertEquals("ATTACHMENT_NOT_TEMPORARY", error.code());
        verify(media, never()).delete(anyString(), any(), anyString(), anyString());
    }

    @Test
    void administratorReadsInternalAndOwnsOnlyOwnTemporaryAttachment() {
        when(repository.exists(71L)).thenReturn(true);
        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                31L, "BOUND", "CONSUMER", 7L, "INTERNAL"));
        when(media.content(eq(new SupportMediaObjectCommand(
                "customer-service/71/19.png")), anyString(), anyString()))
                .thenReturn(new SupportMediaContentSnapshot(
                        "image/png", Base64.getEncoder().encodeToString(PNG)));

        assertArrayEquals(PNG, service.read(71L, 19L,
                SupportAttachmentService.Actor.ADMIN).content());

        when(repository.findAttachment(71L, 19L)).thenReturn(row(
                null, "TEMPORARY", "ADMIN", 30L, null));
        assertEquals("ATTACHMENT_NOT_FOUND", assertThrows(
                SupportBusinessException.class, () -> service.read(
                        71L, 19L, SupportAttachmentService.Actor.ADMIN)).code());
    }

    private MockMultipartFile file() {
        return new MockMultipartFile("file", "evidence.png", "image/png", PNG);
    }

    private SupportMediaObjectSnapshot object() {
        return new SupportMediaObjectSnapshot("customer-service/71/19.png",
                "roamly-business", "evidence.png", "image/png", PNG.length);
    }

    private SupportTicketRepository.AttachmentRow row(Long messageId, String status,
            String uploaderType, long uploaderId, String visibility) {
        return new SupportTicketRepository.AttachmentRow(19L, 71L, messageId, status,
                uploaderType, uploaderId, "customer-service/71/19.png",
                "roamly-business", "evidence.png", "image/png", PNG.length, visibility);
    }
}
