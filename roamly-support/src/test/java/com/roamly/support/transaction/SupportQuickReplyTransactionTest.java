package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 验证快捷回复事实与审计Outbox的同事务入口及删除所有权。 */
class SupportQuickReplyTransactionTest {
    private final SupportTicketRepository repository = mock(SupportTicketRepository.class);
    private final SupportAuditEventStore audits = mock(SupportAuditEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final SupportQuickReplyTransaction transaction =
            new SupportQuickReplyTransaction(repository, audits, identifiers);

    @Test
    void createsPersonalTemplateWithOwnerAndAudit() {
        var admin = admin("9", "CUSTOMER_SERVICE");
        when(identifiers.nextId(transaction)).thenReturn(101L);

        var result = transaction.create(admin, "标题", "内容", "PERSONAL", 7);

        assertEquals("101", result.id());
        assertEquals("9", result.ownerAdminId());
        var order = inOrder(repository, audits);
        order.verify(repository).insertQuickReply(
                101L, "标题", "内容", "PERSONAL", 9L, 7);
        order.verify(audits).appendQuickReply(admin,
                "CUSTOMER_SERVICE_QUICK_REPLY_CREATED", 101L, "PERSONAL", 1L);
    }

    @Test
    void createsTeamTemplateWithoutPersonalOwner() {
        var admin = admin("9", "PLATFORM_ADMIN");
        when(identifiers.nextId(transaction)).thenReturn(102L);

        var result = transaction.create(admin, "团队", "内容", "TEAM", 100);

        assertNull(result.ownerAdminId());
        verify(repository).insertQuickReply(
                102L, "团队", "内容", "TEAM", null, 100);
    }

    @Test
    void ownerDeletesPersonalAndPlatformAdministratorDeletesTeamTemplate() {
        var owner = admin("9", "CUSTOMER_SERVICE");
        when(repository.lockQuickReply(101L)).thenReturn(
                new SupportTicketRepository.QuickReplyRow("PERSONAL", 9L, true));
        transaction.delete(owner, 101L);
        verify(repository).disableQuickReply(101L);
        verify(audits).appendQuickReply(owner,
                "CUSTOMER_SERVICE_QUICK_REPLY_DELETED", 101L, "PERSONAL", 2L);

        var platform = admin("12", "PLATFORM_ADMIN");
        when(repository.lockQuickReply(102L)).thenReturn(
                new SupportTicketRepository.QuickReplyRow("TEAM", null, true));
        transaction.delete(platform, 102L);
        verify(repository).disableQuickReply(102L);
        verify(audits).appendQuickReply(platform,
                "CUSTOMER_SERVICE_QUICK_REPLY_DELETED", 102L, "TEAM", 2L);
    }

    @Test
    void rejectsMissingDisabledOrForeignTemplateBeforeMutation() {
        var admin = admin("9", "CUSTOMER_SERVICE");
        assertEquals("QUICK_REPLY_NOT_FOUND", assertThrows(
                SupportBusinessException.class,
                () -> transaction.delete(admin, 100L)).code());
        when(repository.lockQuickReply(101L)).thenReturn(
                new SupportTicketRepository.QuickReplyRow("PERSONAL", 9L, false));
        assertEquals("QUICK_REPLY_NOT_FOUND", assertThrows(
                SupportBusinessException.class,
                () -> transaction.delete(admin, 101L)).code());
        when(repository.lockQuickReply(102L)).thenReturn(
                new SupportTicketRepository.QuickReplyRow("PERSONAL", 10L, true));
        assertEquals("QUICK_REPLY_FORBIDDEN", assertThrows(
                SupportBusinessException.class,
                () -> transaction.delete(admin, 102L)).code());
        when(repository.lockQuickReply(103L)).thenReturn(
                new SupportTicketRepository.QuickReplyRow("TEAM", null, true));
        assertEquals("QUICK_REPLY_FORBIDDEN", assertThrows(
                SupportBusinessException.class,
                () -> transaction.delete(admin, 103L)).code());
        verify(repository, never()).disableQuickReply(Mockito.anyLong());
    }

    private AdminAuthority admin(String id, String role) {
        return new AdminAuthority(id, role, List.of("CUSTOMER_SERVICE_MANAGE"));
    }
}
