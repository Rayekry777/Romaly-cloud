package com.roamly.finance.service;

import com.roamly.finance.event.FinanceRefundEventStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.trade.RefundReservationReceipt;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** 待审核申请绝不创建执行唤醒，自动通过才可由已提交Outbox触发Worker。 */
class ManagedRefundEventStoreTest {
    @Test void pendingDoesNotPublishExecutionWakeup() { assertTopics("PENDING_REVIEW", false); }
    @Test void autoApprovedPublishesExecutionWakeup() { assertTopics("AUTO_APPROVED", true); }
    private void assertTopics(String decision, boolean wakeup) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataSource source = mock(DataSource.class);
        when(jdbc.getDataSource()).thenReturn(source);
        List<Object> topics = new ArrayList<>();
        TransactionSynchronizationManager.bindResource(source, new Object());
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            new FinanceRefundEventStore(jdbc, mock(PlatformTransactionManager.class), JsonMapper.builder().build())
                    .appendRequested(91L, new RefundReservationReceipt("91", "71", "7", "10", "餐券",
                            300L, decision, List.of()), "request-1", "xid-1");
            mockingDetails(jdbc).getInvocations().stream()
                    .filter(call -> call.getMethod().getName().equals("update"))
                    .forEach(call -> topics.add(call.getArguments()[9]));
            assertEquals(wakeup, topics.contains("roamly.refund-execution"));
            assertEquals(wakeup ? 3 : 2, topics.size());
        } finally {
            TransactionSynchronizationManager.unbindResource(source);
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
