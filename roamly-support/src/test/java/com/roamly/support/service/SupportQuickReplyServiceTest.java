package com.roamly.support.service;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.transaction.SupportQuickReplyTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.support.dto.CustomerServiceQuickReplyDTO;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 固定快捷回复的读取范围、scope归一和平台管理员团队边界。 */
class SupportQuickReplyServiceTest {
    private final SupportAdminAuthority authority = Mockito.mock(SupportAdminAuthority.class);
    private final SupportTicketRepository repository =
            Mockito.mock(SupportTicketRepository.class);
    private final SupportQuickReplyTransaction transaction =
            Mockito.mock(SupportQuickReplyTransaction.class);
    private final SupportQuickReplyService service =
            new SupportQuickReplyService(authority, repository, transaction);

    @Test
    void readsPersonalAndTeamTemplatesForCurrentAdministrator() {
        var admin = admin("9", "CUSTOMER_SERVICE", "CUSTOMER_SERVICE_READ");
        var items = List.of(new CustomerServiceQuickReplyVO(
                "11", "标题", "内容", "PERSONAL", "9", 100));
        when(authority.requireRead()).thenReturn(admin);
        when(repository.listQuickReplies(9L)).thenReturn(items);

        assertEquals(items, service.list());
    }

    @Test
    void normalizesPersonalCreateAndAppliesDefaultSortOrder() {
        var admin = admin("9", "CUSTOMER_SERVICE", "CUSTOMER_SERVICE_MANAGE");
        var result = Mockito.mock(CustomerServiceQuickReplyVO.class);
        when(authority.requireManage()).thenReturn(admin);
        when(transaction.create(admin, "标题", "内容", "PERSONAL", 100))
                .thenReturn(result);

        assertEquals(result, service.create(new CustomerServiceQuickReplyDTO(
                " 标题 ", " 内容 ", " personal ", null)));
    }

    @Test
    void rejectsUnknownScopeAndNonPlatformTeamTemplateBeforeTransaction() {
        var customerService = admin(
                "9", "CUSTOMER_SERVICE", "CUSTOMER_SERVICE_MANAGE");
        when(authority.requireManage()).thenReturn(customerService);

        assertEquals("INVALID_QUICK_REPLY_SCOPE", assertThrows(
                SupportBusinessException.class, () -> service.create(
                        new CustomerServiceQuickReplyDTO(
                                "标题", "内容", "UNKNOWN", 2))).code());
        assertEquals("TEAM_QUICK_REPLY_FORBIDDEN", assertThrows(
                SupportBusinessException.class, () -> service.create(
                        new CustomerServiceQuickReplyDTO(
                                "标题", "内容", "TEAM", 2))).code());
        verify(transaction, never()).create(Mockito.any(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyInt());
    }

    @Test
    void delegatesDeleteAfterManageAuthorization() {
        var admin = admin("9", "CUSTOMER_SERVICE", "CUSTOMER_SERVICE_MANAGE");
        when(authority.requireManage()).thenReturn(admin);

        service.delete(11L);

        verify(transaction).delete(admin, 11L);
    }

    private AdminAuthority admin(String id, String role, String permission) {
        return new AdminAuthority(id, role, List.of(permission));
    }
}
