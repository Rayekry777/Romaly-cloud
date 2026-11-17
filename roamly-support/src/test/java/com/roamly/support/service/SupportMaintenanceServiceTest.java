package com.roamly.support.service;

import com.roamly.support.repository.SupportTicketRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** 固定SLA刷新与空闲关闭各自只委托一条support本库维护命令。 */
class SupportMaintenanceServiceTest {
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final SupportMaintenanceService service = new SupportMaintenanceService(tickets);

    @Test
    void refreshesOnlyThroughOwnedRepository() {
        when(tickets.refreshSlaBreaches()).thenReturn(3);
        assertEquals(3, service.refreshSlaBreaches());
        verify(tickets).refreshSlaBreaches();
    }

    @Test
    void closesIdleTicketsThroughOwnedRepository() {
        when(tickets.closeIdleTickets()).thenReturn(2);
        assertEquals(2, service.closeIdleTickets());
        verify(tickets).closeIdleTickets();
    }
}
