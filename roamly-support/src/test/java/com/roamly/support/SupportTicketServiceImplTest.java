package com.roamly.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.result.PageResult;
import com.ray.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.ConsumerSummary;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证消费者身份、分页边界和越权隐藏语义。 */
class SupportTicketServiceImplTest {
    private SupportConsumerAuthority authority;
    private SupportTicketRepository repository;
    private SupportTicketServiceImpl service;

    @BeforeEach
    void setUp() {
        authority = mock(SupportConsumerAuthority.class);
        repository = mock(SupportTicketRepository.class);
        when(authority.require()).thenReturn(new ConsumerSummary("7", "用户", null));
        service = new SupportTicketServiceImpl(authority, repository);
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
}
