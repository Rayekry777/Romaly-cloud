package com.roamly.support.service.impl;

import com.roamly.support.client.SupportRelatedContextGateway;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportConsumerAuthority;
import com.roamly.support.security.SupportMerchantAuthority;
import com.roamly.support.transaction.SupportTicketCreateTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceCreateDTO;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证消费者身份、分页边界和越权隐藏语义。 */
class SupportTicketServiceImplTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(
            Instant.parse("2026-10-28T01:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 28, 9, 0);
    private SupportConsumerAuthority authority;
    private SupportMerchantAuthority merchantAuthority;
    private SupportTicketRepository repository;
    private SupportTicketServiceImpl service;
    private IdentifierGenerator identifiers;
    private SupportRelatedContextGateway relatedContext;
    private SupportTicketCreateTransaction creates;

    @BeforeEach
    void setUp() {
        authority = mock(SupportConsumerAuthority.class);
        merchantAuthority = mock(SupportMerchantAuthority.class);
        repository = mock(SupportTicketRepository.class);
        identifiers = mock(IdentifierGenerator.class);
        relatedContext = mock(SupportRelatedContextGateway.class);
        creates = mock(SupportTicketCreateTransaction.class);
        when(authority.require()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(merchantAuthority.require()).thenReturn(new MerchantAuthority(
                "17", "OWNER", "ACTIVE", "27", List.of("SHOP_MANAGE"),
                "负责人", "测试门店", null, "ACTIVE"));
        service = new SupportTicketServiceImpl(
                authority, merchantAuthority, repository, identifiers,
                FIXED_CLOCK, relatedContext, creates);
    }

    @Test
    void createsOnlyAfterAuthoritativeRelatedContextValidation() {
        CustomerServiceCreateDTO request = new CustomerServiceCreateDTO(
                "ORDER", "  支付问题  ", "详情", "71", "81", null, null, List.of());
        var related = new SupportRelatedContextGateway.RelatedIds(71L, 81L, null, null);
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(expected.id()).thenReturn("99");
        when(relatedContext.resolve(7L, "71", "81", null, null)).thenReturn(related);
        when(creates.create(7L, request, related)).thenReturn(expected);

        assertSame(expected, service.createForConsumer(request));

        verify(relatedContext).resolve(7L, "71", "81", null, null);
        verify(creates).create(7L, request, related);
    }

    @Test
    void listsOnlyCurrentConsumerTickets() {
        PageResult<CustomerServiceTicketVO> expected = new PageResult<>(List.of(), 2, 10, 0);
        when(repository.listConsumer(7L, 2, 10)).thenReturn(expected);

        assertSame(expected, service.listForConsumer(2, 10));
        verify(repository).listConsumer(7L, 2, 10);
    }

    @Test
    void rejectsInvalidPagingBeforeDatabaseRead() {
        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.listForConsumer(0, 101));
        assertEquals(400, error.status());
        assertEquals("VALIDATION_FAILED", error.code());
    }

    @Test
    void hidesMissingOrForeignTicketAsNotFound() {
        when(repository.findConsumer(7L, 99L)).thenReturn(null);

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.getForConsumer(99L));
        assertEquals(404, error.status());
        assertEquals("TICKET_NOT_FOUND", error.code());
    }

    @Test
    void returnsOwnedTicket() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);

        assertSame(expected, service.getForConsumer(99L));
    }

    @Test
    void listsOnlyCurrentMerchantAccountTickets() {
        PageResult<CustomerServiceTicketVO> expected = new PageResult<>(List.of(), 2, 10, 0);
        when(repository.listMerchant(17L, 2, 10)).thenReturn(expected);

        assertSame(expected, service.listForMerchant(2, 10));
        verify(repository).listMerchant(17L, 2, 10);
    }

    @Test
    void hidesForeignMerchantAccountTicket() {
        when(repository.findMerchant(17L, 99L)).thenReturn(null);

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.getForMerchant(99L));

        assertEquals(404, error.status());
        assertEquals("TICKET_NOT_FOUND", error.code());
    }

    @Test
    void returnsOwnedMerchantAccountTicket() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.findMerchant(17L, 99L)).thenReturn(expected);

        assertSame(expected, service.getForMerchant(99L));
    }

    @Test
    void createsMerchantTicketAfterAuthoritativeShopValidation() {
        CustomerServiceCreateDTO request = new CustomerServiceCreateDTO(
                "ORDER", "支付问题", "详情", "71", "81", null, null, List.of());
        var related = new SupportRelatedContextGateway.RelatedIds(71L, 81L, null, null);
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(expected.id()).thenReturn("99");
        when(relatedContext.resolveMerchant(27L, "71", "81", null, null))
                .thenReturn(related);
        when(creates.createMerchant(17L, 27L, request, related)).thenReturn(expected);

        assertSame(expected, service.createForMerchant(request));

        verify(relatedContext).resolveMerchant(27L, "71", "81", null, null);
        verify(creates).createMerchant(17L, 27L, request, related);
    }

    @Test
    void advancesMerchantReadCursorToNewestReturnedMessage() {
        var page = new CustomerServiceMessagePageVO(
                List.of(mock(com.roamly.support.vo.CustomerServiceMessageVO.class)),
                "11", "12", false);
        when(repository.ownedByMerchant(17L, 99L)).thenReturn(true);
        when(repository.merchantMessagePage(99L, null, 10L, 30)).thenReturn(page);
        when(identifiers.nextId(service)).thenReturn(88L);

        assertSame(page, service.messagesForMerchant(99L, null, 10L, 30));
        verify(repository).advanceMerchantCursor(88L, 99L, 17L, 12L);
    }

    @Test
    void repliesAndWakesAssignedMerchantTicket() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.lockMerchant(17L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "WAITING_MERCHANT", 8L, null, 3));
        when(identifiers.nextId(service)).thenReturn(88L);
        when(repository.findMerchant(17L, 99L)).thenReturn(expected);
        CustomerServiceReplyDTO request = new CustomerServiceReplyDTO(
                "  已补充凭证  ", null, List.of("301"));

        assertSame(expected, service.replyForMerchant(99L, request));

        verify(repository).insertMerchantMessage(
                88L, 99L, 17L, "已补充凭证", "TEXT");
        verify(repository).bindMerchantAttachments(
                99L, 88L, 17L, List.of(301L), NOW);
        verify(repository).completeMerchantReply(99L, 3, "CLAIMED", NOW);
    }

    @Test
    void rejectsMerchantReplyWhileWaitingForConsumer() {
        when(repository.lockMerchant(17L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "WAITING_CUSTOMER", 8L, null, 3));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.replyForMerchant(99L,
                        new CustomerServiceReplyDTO("内容", "TEXT", List.of())));

        assertEquals(409, error.status());
        assertEquals("TICKET_STATE_CONFLICT", error.code());
    }

    @Test
    void rejectsConflictingMessageCursorsAfterOwnershipCheck() {
        when(repository.ownedByConsumer(7L, 99L)).thenReturn(true);

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.messagesForConsumer(99L, 10L, 11L, 30));

        assertEquals(400, error.status());
        assertEquals("MESSAGE_CURSOR_CONFLICT", error.code());
    }

    @Test
    void advancesReadCursorToNewestReturnedMessage() {
        var page = new CustomerServiceMessagePageVO(
                List.of(mock(com.roamly.support.vo.CustomerServiceMessageVO.class)),
                "11", "12", false);
        when(repository.ownedByConsumer(7L, 99L)).thenReturn(true);
        when(repository.messagePage(99L, null, 10L, 30)).thenReturn(page);
        when(identifiers.nextId(service)).thenReturn(88L);

        assertSame(page, service.messagesForConsumer(99L, null, 10L, 30));
        verify(repository).advanceConsumerCursor(88L, 99L, 7L, 12L);
    }

    @Test
    void closesConsumerTicketFromAllowedState() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "WAITING_CUSTOMER", 8L, null, 3));
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);

        assertSame(expected, service.closeForConsumer(99L));
        verify(repository).closeLocked(99L, 3, NOW);
    }

    @Test
    void rejectsClosingClaimedTicket() {
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState("CLAIMED", 8L, null, 3));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.closeForConsumer(99L));

        assertEquals(409, error.status());
        assertEquals("INVALID_TICKET_TRANSITION", error.code());
    }

    @Test
    void reopensClosedAssignedTicketAsClaimedInsideWindow() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "CLOSED", 8L, NOW.plusSeconds(1), 4));
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);

        assertSame(expected, service.reopenForConsumer(99L));
        verify(repository).reopenLocked(99L, 4, "CLAIMED", NOW);
    }

    @Test
    void reopensResolvedUnassignedTicketAsOpen() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState("RESOLVED", null, null, 5));
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);

        assertSame(expected, service.reopenForConsumer(99L));
        verify(repository).reopenLocked(99L, 5, "OPEN", NOW);
    }

    @Test
    void rejectsExpiredClosedTicketReopening() {
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "CLOSED", null, NOW.minusNanos(1), 6));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.reopenForConsumer(99L));

        assertEquals(409, error.status());
        assertEquals("TICKET_REOPEN_EXPIRED", error.code());
    }

    @Test
    void hidesForeignTicketDuringLifecycleMutation() {
        when(repository.lockConsumer(7L, 99L)).thenReturn(null);

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.closeForConsumer(99L));

        assertEquals(404, error.status());
        assertEquals("TICKET_NOT_FOUND", error.code());
    }

    @Test
    void repliesAndWakesAssignedConsumerTicket() {
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState(
                        "WAITING_CUSTOMER", 8L, null, 3));
        when(identifiers.nextId(service)).thenReturn(88L);
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);
        CustomerServiceReplyDTO request = new CustomerServiceReplyDTO(
                "  已补充材料  ", null, List.of("101", "102"));

        assertSame(expected, service.replyForConsumer(99L, request));

        verify(repository).insertConsumerMessage(88L, 99L, 7L, "已补充材料", "TEXT");
        verify(repository).bindConsumerAttachments(
                99L, 88L, 7L, List.of(101L, 102L), NOW);
        verify(repository).completeConsumerReply(99L, 3, "CLAIMED", NOW);
    }

    @Test
    void rejectsReplyToClosedTicket() {
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState("CLOSED", 8L, NOW, 4));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.replyForConsumer(99L,
                        new CustomerServiceReplyDTO("内容", "TEXT", List.of())));

        assertEquals(409, error.status());
        assertEquals("TICKET_CLOSED", error.code());
    }

    @Test
    void rejectsDuplicateReplyAttachments() {
        when(repository.lockConsumer(7L, 99L)).thenReturn(
                new SupportTicketRepository.TicketState("OPEN", null, null, 0));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> service.replyForConsumer(99L,
                        new CustomerServiceReplyDTO(
                                "内容", "ATTACHMENT", List.of("101", "101"))));

        assertEquals(400, error.status());
        assertEquals("DUPLICATE_ATTACHMENT", error.code());
    }
}
