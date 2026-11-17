package com.roamly.support.service;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.security.SupportTransferTargetAuthority;
import com.roamly.support.transaction.SupportTicketTransferTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.support.dto.CustomerServiceTransferDTO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceTransferVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定转交远程校验与本地事务的先后边界，并验证历史归属。 */
class SupportTransferServiceTest {
    private final SupportAdminAuthority authority = mock(SupportAdminAuthority.class);
    private final SupportTransferTargetAuthority targets =
            mock(SupportTransferTargetAuthority.class);
    private final SupportTicketTransferTransaction transaction =
            mock(SupportTicketTransferTransaction.class);
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final SupportTransferService service =
            new SupportTransferService(authority, targets, transaction, tickets);

    @Test
    void validatesTargetBeforeOpeningLocalTransferTransaction() {
        AdminAuthority operator = new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE"));
        CustomerServiceTicketVO result = mock(CustomerServiceTicketVO.class);
        when(authority.requireManage()).thenReturn(operator);
        when(transaction.execute(operator, 71L, 10L, " 轮班交接 ")).thenReturn(result);
        var request = new CustomerServiceTransferDTO("10", " 轮班交接 ");

        assertEquals(result, service.transfer(71L, request));

        var order = inOrder(authority, targets, transaction);
        order.verify(authority).requireManage();
        order.verify(targets).requireEligible(10L);
        order.verify(transaction).execute(operator, 71L, 10L, " 轮班交接 ");
    }

    @Test
    void targetFailureDoesNotEnterLocalTransaction() {
        when(authority.requireManage()).thenReturn(new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE")));
        when(targets.requireEligible(10L)).thenThrow(
                SupportBusinessException.badRequest(
                        "INVALID_TRANSFER_TARGET", "目标账号不是启用的平台客服"));

        assertEquals("INVALID_TRANSFER_TARGET", assertThrows(
                SupportBusinessException.class, () -> service.transfer(
                        71L, new CustomerServiceTransferDTO("10", "原因"))).code());
        verify(transaction, never()).execute(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void readsOrderedTransferHistoryAfterReadAuthorization() {
        CustomerServiceTransferVO item = new CustomerServiceTransferVO(
                "1", "71", "9", "10", "9", "原因", LocalDateTime.now());
        when(tickets.exists(71L)).thenReturn(true);
        when(tickets.listTransfers(71L)).thenReturn(List.of(item));

        assertEquals(List.of(item), service.transfers(71L));
        verify(authority).requireRead();
    }
}
