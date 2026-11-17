package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定工单转交、历史、消息和审计Outbox的support本地事务事实。 */
class SupportTicketTransferTransactionTest {
    private static final LocalDateTime NOW = LocalDateTime.of(
            2026, 10, 29, 15, 0, 0);
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final SupportAuditEventStore audits = mock(SupportAuditEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final CustomerServiceTicketVO view = mock(CustomerServiceTicketVO.class);
    private final SupportTicketTransferTransaction transaction =
            new SupportTicketTransferTransaction(tickets, audits, identifiers,
                    Clock.fixed(Instant.parse("2026-10-29T07:00:00Z"),
                            ZoneId.of("Asia/Shanghai")));

    @BeforeEach
    void setUp() {
        when(identifiers.nextId(transaction)).thenReturn(201L, 202L);
        when(tickets.findAdmin(9L, 71L)).thenReturn(view);
    }

    @Test
    void transfersWaitingTicketAndAppendsImmutableFacts() {
        when(tickets.lockAdmin(71L)).thenReturn(
                new SupportTicketRepository.AdminTicketState(
                        "WAITING_CUSTOMER", "CONSUMER", 9L, 4));
        AdminAuthority operator = new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE"));

        assertEquals(view, transaction.execute(operator, 71L, 10L, " 轮班交接 "));

        verify(tickets).completeTransfer(71L, 4, 10L, NOW);
        verify(tickets).insertTransfer(201L, 71L, 9L, 10L, 9L, "轮班交接");
        verify(tickets).insertSystemMessage(
                202L, 71L, 9L, "工单已转交给其他客服");
        verify(tickets).completeSystemMessage(71L, NOW);
        verify(audits).append(operator,
                "CUSTOMER_SERVICE_TICKET_TRANSFERRED", 71L, 5L);
    }

    @Test
    void rejectsUnclaimedSameResolvedAndWrongAssigneeBeforeMutation() {
        when(tickets.lockAdmin(71L)).thenReturn(state("OPEN", null));
        assertEquals("TICKET_NOT_CLAIMED", error(() -> transaction.execute(
                operator("CUSTOMER_SERVICE"), 71L, 10L, "原因")));

        when(tickets.lockAdmin(71L)).thenReturn(state("CLAIMED", 9L));
        assertEquals("SAME_ASSIGNEE", error(() -> transaction.execute(
                operator("CUSTOMER_SERVICE"), 71L, 9L, "原因")));

        when(tickets.lockAdmin(71L)).thenReturn(state("RESOLVED", 9L));
        assertEquals("TICKET_NOT_TRANSFERABLE", error(() -> transaction.execute(
                operator("CUSTOMER_SERVICE"), 71L, 10L, "原因")));

        when(tickets.lockAdmin(71L)).thenReturn(state("CLAIMED", 8L));
        assertEquals("TICKET_ASSIGNEE_REQUIRED", error(() -> transaction.execute(
                operator("CUSTOMER_SERVICE"), 71L, 10L, "原因")));
        verify(tickets, never()).completeTransfer(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void platformAdministratorMayTransferAnotherAssigneesTicket() {
        when(tickets.lockAdmin(71L)).thenReturn(state("CLAIMED", 8L));

        assertEquals(view, transaction.execute(
                operator("PLATFORM_ADMIN"), 71L, 10L, "治理转交"));
        verify(tickets).insertTransfer(201L, 71L, 8L, 10L, 9L, "治理转交");
    }

    private AdminAuthority operator(String role) {
        return new AdminAuthority("9", role, List.of("CUSTOMER_SERVICE_MANAGE"));
    }

    private SupportTicketRepository.AdminTicketState state(
            String status, Long assignee) {
        return new SupportTicketRepository.AdminTicketState(
                status, "CONSUMER", assignee, 4);
    }

    private String error(Runnable action) {
        return assertThrows(SupportBusinessException.class, action::run).code();
    }
}
