package com.roamly.trade.service;

import com.roamly.trade.event.TradeAuditEventStore;
import com.roamly.trade.repository.RedemptionNoteRepository;
import com.roamly.trade.transaction.RedemptionNoteTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.exception.BusinessException;
import java.sql.Connection;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 验证参数化单列更新及真实Spring本地事务拦截，资金调用不进入该边界。 */
class RedemptionNotePersistenceTest {
    @Test void sqlScopesBothLockAndSingleColumnUpdateWithoutChangingHistoricalFields() {
        var jdbc = mock(JdbcTemplate.class);
        var repository = new RedemptionNoteRepository(jdbc);
        when(jdbc.queryForList("SELECT id FROM voucher_redemption WHERE id=? AND shop_id=? FOR UPDATE",
                Long.class, 9L, 3L)).thenReturn(List.of(9L));
        assertTrue(repository.lock(9, 3));
        repository.update(9, 3, "x' ; DROP TABLE user_voucher; --");
        verify(jdbc).update("UPDATE voucher_redemption SET merchant_note=? WHERE id=? AND shop_id=?",
                "x' ; DROP TABLE user_voucher; --", 9L, 3L);
        verify(jdbc).queryForList("SELECT id FROM voucher_redemption WHERE id=? AND shop_id=? FOR UPDATE",
                Long.class, 9L, 3L);
        verifyNoMoreInteractions(jdbc);
    }

    @Test void noteAndSuccessEventRunBeforeOneLocalCommit() throws Exception {
        var repository = mock(RedemptionNoteRepository.class);
        var events = mock(TradeAuditEventStore.class);
        var connection = connection();
        var manager = manager(connection);
        when(repository.lock(9, 3)).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive()); return true;
        });
        doAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive()); return null;
        }).when(events).appendNote("7", 9, "SUCCEEDED", "备注已更新", "trace");
        proxy(repository, events, manager).update(9, 3, "7", "x", "trace");
        var order = inOrder(repository, events, connection);
        order.verify(repository).lock(9, 3); order.verify(repository).update(9, 3, "x");
        order.verify(events).appendNote("7", 9, "SUCCEEDED", "备注已更新", "trace");
        order.verify(connection).commit();
        verify(connection, never()).rollback();
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test void outboxInsertFailureRollsBackTheNoteUpdateBeforeAnythingCommits() throws Exception {
        var repository = mock(RedemptionNoteRepository.class);
        var events = mock(TradeAuditEventStore.class);
        var connection = connection();
        when(repository.lock(9, 3)).thenReturn(true);
        var error = new IllegalStateException("Outbox insert failed");
        doThrow(error).when(events).appendNote("7", 9, "SUCCEEDED", "备注已清空", "trace");
        assertSame(error, assertThrows(IllegalStateException.class,
                () -> proxy(repository, events, manager(connection)).update(9, 3, "7", null, "trace")));
        verify(repository).update(9, 3, null); verify(connection).rollback(); verify(connection, never()).commit();
    }

    @Test void missingLockedResourceHasNoUpdateOrSuccessAudit() throws Exception {
        var repository = mock(RedemptionNoteRepository.class);
        var events = mock(TradeAuditEventStore.class);
        var connection = connection();
        assertEquals("REDEMPTION_NOT_FOUND", assertThrows(BusinessException.class,
                () -> proxy(repository, events, manager(connection)).update(9, 3, "7", "x", "trace")).code());
        verify(repository, never()).update(anyLong(), anyLong(), any()); verifyNoInteractions(events);
        verify(connection).rollback(); verify(connection, never()).commit();
    }

    @Test void failureAuditCommitsIndependentlyEvenWhenTheOuterTransactionRollsBack() throws Exception {
        var repository = mock(RedemptionNoteRepository.class);
        var events = mock(TradeAuditEventStore.class);
        var outer = connection(); var independent = connection();
        var datasource = mock(DataSource.class);
        when(datasource.getConnection()).thenReturn(outer, independent);
        var manager = new DataSourceTransactionManager(datasource);
        var transaction = proxy(repository, events, manager);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            transaction.failed(9, "7", "trace"); status.setRollbackOnly();
        });
        verify(events).appendNote("7", 9, "FAILED", "业务事务已回滚", "trace");
        verify(independent).commit(); verify(outer).rollback(); verifyNoInteractions(repository);
    }

    private Connection connection() throws Exception {
        var connection = mock(Connection.class); when(connection.getAutoCommit()).thenReturn(true); return connection;
    }
    private DataSourceTransactionManager manager(Connection connection) throws Exception {
        var datasource = mock(DataSource.class); when(datasource.getConnection()).thenReturn(connection);
        return new DataSourceTransactionManager(datasource);
    }
    private RedemptionNoteTransaction proxy(RedemptionNoteRepository repository, TradeAuditEventStore events,
            DataSourceTransactionManager manager) {
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(manager); advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(new RedemptionNoteTransaction(repository, events)); factory.addAdvice(advice);
        return (RedemptionNoteTransaction) factory.getProxy();
    }
}
