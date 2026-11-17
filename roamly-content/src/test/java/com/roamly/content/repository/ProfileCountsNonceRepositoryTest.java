package com.roamly.content.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.dao.DuplicateKeyException;
import org.mockito.ArgumentCaptor;

class ProfileCountsNonceRepositoryTest {
    @Test void nonceCommitIsIndependentAndReplayCannotReenterBusinessRead() {
        var jdbc=mock(JdbcTemplate.class);var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var repository=new ProfileCountsNonceRepository(jdbc,manager);
        assertTrue(repository.claim("roamly-identity","nonce-1"));
        var definition=ArgumentCaptor.forClass(TransactionDefinition.class);verify(manager,times(2)).getTransaction(definition.capture());
        assertTrue(definition.getAllValues().stream().allMatch(v->v.getPropagationBehavior()==TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        verify(manager,times(2)).commit(any());
        doThrow(new DuplicateKeyException("already used")).when(jdbc).update(startsWith("INSERT INTO command_deduplication"),eq("roamly-identity"),eq("nonce-1"),anyString());
        assertFalse(repository.claim("roamly-identity","nonce-1"));verify(manager).rollback(any());
        verify(jdbc,atLeastOnce()).update(contains("INTERVAL 65 SECOND LIMIT 100"),eq("roamly-identity"));
    }
}
