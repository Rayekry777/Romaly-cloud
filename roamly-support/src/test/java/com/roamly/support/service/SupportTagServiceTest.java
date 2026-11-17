package com.roamly.support.service;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.transaction.SupportTicketTagTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.support.dto.CustomerServiceTagUpdateDTO;
import com.roamly.support.vo.CustomerServiceTagVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 固定标签读取权限、字符串ID和重复集合的单体契约。 */
class SupportTagServiceTest {
    private final SupportAdminAuthority authority = Mockito.mock(SupportAdminAuthority.class);
    private final SupportTicketRepository tickets = Mockito.mock(SupportTicketRepository.class);
    private final SupportTicketTagTransaction transaction =
            Mockito.mock(SupportTicketTagTransaction.class);
    private final SupportTagService service =
            new SupportTagService(authority, tickets, transaction);

    @Test
    void readsEnabledDictionaryAfterReadAuthorization() {
        List<CustomerServiceTagVO> items = List.of(
                new CustomerServiceTagVO("3", "REFUND", "退款", "#f00"));
        when(tickets.listEnabledTags()).thenReturn(items);

        assertEquals(items, service.tags());
        verify(authority).requireRead();
    }

    @Test
    void preservesRequestedOrderForAtomicReplacement() {
        AdminAuthority operator = new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE"));
        CustomerServiceTicketVO result = Mockito.mock(CustomerServiceTicketVO.class);
        when(authority.requireManage()).thenReturn(operator);
        when(transaction.execute(operator, 71L, List.of(3L, 2L))).thenReturn(result);

        assertEquals(result, service.replace(71L,
                new CustomerServiceTagUpdateDTO(List.of("3", "2"))));
    }

    @Test
    void rejectsDuplicateOrInvalidIdentifiersBeforeTransaction() {
        when(authority.requireManage()).thenReturn(new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE")));

        assertEquals("DUPLICATE_TAG", assertThrows(SupportBusinessException.class,
                () -> service.replace(71L,
                        new CustomerServiceTagUpdateDTO(List.of("3", "3")))).code());
        assertEquals("INVALID_ID", assertThrows(SupportBusinessException.class,
                () -> service.replace(71L,
                        new CustomerServiceTagUpdateDTO(List.of("bad")))).code());
        verify(transaction, never()).execute(
                Mockito.any(), Mockito.anyLong(), Mockito.anyList());
    }
}
