package com.roamly.support.transaction;

import com.roamly.support.client.SupportRelatedContextGateway;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.dto.CustomerServiceCreateDTO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SupportTicketCreateTransactionTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-28T01:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 28, 9, 0);
    private SupportTicketRepository repository;
    private IdentifierGenerator identifiers;
    private SupportTicketCreateTransaction transaction;

    @BeforeEach
    void setUp() {
        repository = mock(SupportTicketRepository.class);
        identifiers = mock(IdentifierGenerator.class);
        transaction = new SupportTicketCreateTransaction(repository, identifiers, CLOCK);
    }

    @Test
    void createsTicketMessageAndAttachmentsAtomically() {
        var request = new CustomerServiceCreateDTO(
                " order ", "  支付问题  ", "  详细描述  ", "71", "81", null, null,
                List.of("101", "102"));
        var related = new SupportRelatedContextGateway.RelatedIds(71L, 81L, null, null);
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(identifiers.nextId(transaction)).thenReturn(99L, 199L);
        when(repository.findConsumer(7L, 99L)).thenReturn(expected);

        assertSame(expected, transaction.create(7L, request, related));

        verify(repository).insertConsumerTicket(
                99L, "CS00000000000099", "ORDER", 7L, related,
                "支付问题", "详细描述", NOW);
        verify(repository).insertConsumerMessage(
                199L, 99L, 7L, "详细描述", "ATTACHMENT");
        verify(repository).bindConsumerAttachments(
                99L, 199L, 7L, List.of(101L, 102L), NOW);
    }

    @Test
    void createsMerchantTicketWithAuthoritativeShopAndAttachments() {
        var request = new CustomerServiceCreateDTO(
                "REFUND", "退款问题", " 请核对 ", "71", null, "101", null,
                List.of("301"));
        var related = new SupportRelatedContextGateway.RelatedIds(71L, null, 101L, null);
        CustomerServiceTicketVO expected = mock(CustomerServiceTicketVO.class);
        when(identifiers.nextId(transaction)).thenReturn(99L, 199L);
        when(repository.findMerchant(17L, 99L)).thenReturn(expected);

        assertSame(expected, transaction.createMerchant(17L, 27L, request, related));

        verify(repository).insertMerchantTicket(
                99L, "CS00000000000099", "REFUND", 17L, 27L, related,
                "退款问题", "请核对", NOW);
        verify(repository).insertMerchantMessage(
                199L, 99L, 17L, "请核对", "ATTACHMENT");
        verify(repository).bindMerchantAttachments(
                99L, 199L, 17L, List.of(301L), NOW);
    }

    @Test
    void allowsTicketWithoutInitialMessage() {
        var request = new CustomerServiceCreateDTO(
                "GENERAL", "咨询", "  ", null, null, null, null, List.of());
        var related = new SupportRelatedContextGateway.RelatedIds(null, null, null, null);
        when(identifiers.nextId(transaction)).thenReturn(99L);
        transaction.create(7L, request, related);
        verify(repository).insertConsumerTicket(
                99L, "CS00000000000099", "GENERAL", 7L, related,
                "咨询", null, NOW);
    }

    @Test
    void rejectsAttachmentsWithoutDescription() {
        var request = new CustomerServiceCreateDTO(
                "GENERAL", "咨询", null, null, null, null, null, List.of("101"));
        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> transaction.create(7L, request,
                        new SupportRelatedContextGateway.RelatedIds(null, null, null, null)));
        assertEquals(400, error.status());
        assertEquals("ATTACHMENT_REQUIRES_MESSAGE", error.code());
    }

    @Test
    void rejectsInvalidTypeAndDuplicateAttachment() {
        var invalidType = new CustomerServiceCreateDTO(
                "OTHER", "咨询", null, null, null, null, null, List.of());
        assertEquals("INVALID_TICKET_TYPE", assertThrows(SupportBusinessException.class,
                () -> transaction.create(7L, invalidType,
                        new SupportRelatedContextGateway.RelatedIds(null, null, null, null))).code());

        var duplicate = new CustomerServiceCreateDTO(
                "GENERAL", "咨询", "内容", null, null, null, null,
                List.of("101", "101"));
        assertEquals("DUPLICATE_ATTACHMENT", assertThrows(SupportBusinessException.class,
                () -> transaction.create(7L, duplicate,
                        new SupportRelatedContextGateway.RelatedIds(null, null, null, null))).code());
    }
}
