package com.roamly.support.service.impl;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceMessageVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定管理端队列白名单、资源不存在隐藏和管理员游标语义。 */
class SupportAdminQueryServiceImplTest {
    private final SupportAdminAuthority authority = mock(SupportAdminAuthority.class);
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final SupportAdminQueryServiceImpl service =
            new SupportAdminQueryServiceImpl(authority, tickets, identifiers);

    @Test
    void normalizesAndDelegatesFixedQueueFilters() {
        when(authority.requireRead()).thenReturn(admin());
        PageResult<CustomerServiceTicketVO> expected = new PageResult<>(List.of(), 2, 10, 0);
        when(tickets.listAdmin(9, "MINE", "OPEN", "MERCHANT", 7L, 2, 10))
                .thenReturn(expected);

        assertEquals(expected, service.list(" mine ", "open", "merchant", 7L, 2, 10));
        verify(tickets).listAdmin(9, "MINE", "OPEN", "MERCHANT", 7L, 2, 10);
    }

    @Test
    void rejectsUnknownQueueStatusAndApplicant() {
        when(authority.requireRead()).thenReturn(admin());
        assertEquals("INVALID_CUSTOMER_SERVICE_QUEUE",
                assertThrows(SupportBusinessException.class,
                        () -> service.list("OTHER", null, null, null, 1, 20)).code());
        assertEquals("INVALID_TICKET_STATUS",
                assertThrows(SupportBusinessException.class,
                        () -> service.list(null, "OTHER", null, null, 1, 20)).code());
        assertEquals("INVALID_APPLICANT_TYPE",
                assertThrows(SupportBusinessException.class,
                        () -> service.list(null, null, "ADMIN", null, 1, 20)).code());
    }

    @Test
    void returnsNotFoundForMissingTicket() {
        when(authority.requireRead()).thenReturn(admin());
        assertEquals("TICKET_NOT_FOUND", assertThrows(SupportBusinessException.class,
                () -> service.get(88)).code());
        when(tickets.exists(88)).thenReturn(false);
        assertEquals("TICKET_NOT_FOUND", assertThrows(SupportBusinessException.class,
                () -> service.messages(88, null, null, 30)).code());
        verify(tickets, never()).adminMessagePage(88, null, null, 30);
    }

    @Test
    void advancesCurrentAdminCursorToNewestVisibleMessage() {
        when(authority.requireRead()).thenReturn(admin());
        when(tickets.exists(88)).thenReturn(true);
        CustomerServiceMessageVO message = new CustomerServiceMessageVO(
                "101", "88", "SYSTEM", "9", "INTERNAL", "SYSTEM",
                "工单已被客服认领", LocalDateTime.now(), List.of());
        CustomerServiceMessagePageVO page = new CustomerServiceMessagePageVO(
                List.of(message), "101", "101", false);
        when(tickets.adminMessagePage(88, null, null, 30)).thenReturn(page);
        when(identifiers.nextId(service)).thenReturn(700L);

        assertEquals(page, service.messages(88, null, null, 30));
        verify(tickets).advanceAdminCursor(700, 88, 9, 101);
    }

    @Test
    void rejectsConflictingCursorsBeforeReadingMessages() {
        when(authority.requireRead()).thenReturn(admin());
        when(tickets.exists(88)).thenReturn(true);
        assertEquals("MESSAGE_CURSOR_CONFLICT", assertThrows(SupportBusinessException.class,
                () -> service.messages(88, 7L, 8L, 30)).code());
        verify(tickets, never()).adminMessagePage(88, 7L, 8L, 30);
    }

    private AdminAuthority admin() {
        return new AdminAuthority("9", "CUSTOMER_SERVICE",
                List.of("CUSTOMER_SERVICE_READ"));
    }
}
