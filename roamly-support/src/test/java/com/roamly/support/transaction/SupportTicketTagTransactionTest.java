package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 验证标签关系完整替换、校验先后和审计Outbox处于同一事务入口。 */
class SupportTicketTagTransactionTest {
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final SupportAuditEventStore audits = mock(SupportAuditEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final SupportTicketTagTransaction transaction =
            new SupportTicketTagTransaction(tickets, audits, identifiers);
    private final AdminAuthority operator = new AdminAuthority(
            "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE"));

    @Test
    void atomicallyReplacesRelationshipsWithoutChangingTicketVersion() {
        var state = new SupportTicketRepository.AdminTicketState(
                "CLAIMED", "CONSUMER", 9L, 4);
        CustomerServiceTicketVO view = mock(CustomerServiceTicketVO.class);
        when(tickets.lockAdmin(71L)).thenReturn(state);
        when(tickets.countEnabledTags(List.of(3L, 2L))).thenReturn(2);
        when(identifiers.nextId(transaction)).thenReturn(201L, 202L);
        when(tickets.findAdmin(9L, 71L)).thenReturn(view);

        assertEquals(view, transaction.execute(operator, 71L, List.of(3L, 2L)));

        var order = inOrder(tickets, audits);
        order.verify(tickets).lockAdmin(71L);
        order.verify(tickets).countEnabledTags(List.of(3L, 2L));
        order.verify(tickets).deleteTicketTags(71L);
        order.verify(tickets).insertTicketTag(201L, 71L, 3L, 9L);
        order.verify(tickets).insertTicketTag(202L, 71L, 2L, 9L);
        order.verify(audits).append(
                operator, "CUSTOMER_SERVICE_TAGS_REPLACED", 71L, 4L);
        order.verify(tickets).findAdmin(9L, 71L);
    }

    @Test
    void rejectsMissingOrDisabledTagBeforeDeletingExistingRelationships() {
        when(tickets.lockAdmin(71L)).thenReturn(
                new SupportTicketRepository.AdminTicketState(
                        "CLAIMED", "CONSUMER", 9L, 4));
        when(tickets.countEnabledTags(List.of(3L, 8L))).thenReturn(1);

        assertEquals("INVALID_TAG", assertThrows(SupportBusinessException.class,
                () -> transaction.execute(operator, 71L, List.of(3L, 8L))).code());
        verify(tickets, never()).deleteTicketTags(Mockito.anyLong());
        verify(audits, never()).append(
                Mockito.any(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong());
    }

    @Test
    void rejectsMissingTicketWithoutChangingTagFacts() {
        assertEquals("TICKET_NOT_FOUND", assertThrows(SupportBusinessException.class,
                () -> transaction.execute(operator, 71L, List.of())).code());
        verify(tickets, never()).deleteTicketTags(Mockito.anyLong());
    }
}
