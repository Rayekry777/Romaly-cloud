package com.roamly.merchant.transaction;

import com.roamly.merchant.repository.MerchantAvatarChangeStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.util.Optional;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MerchantAvatarTransactionTest {
    private MerchantAccountMapper accounts;
    private MerchantAvatarChangeStore changes;
    private MerchantAvatarTransaction transaction;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "merchant-avatar-test"),
                MerchantAccount.class);
        accounts = mock(MerchantAccountMapper.class);
        changes = mock(MerchantAvatarChangeStore.class);
        transaction = new MerchantAvatarTransaction(accounts, changes);
    }

    @Test
    void updatesReferenceAndAppendsRecoveryFactAtomically() {
        MerchantAccount account = new MerchantAccount().setId(8L).setAvatarMediaId(9L).setVersion(4);
        when(accounts.selectByIdForUpdate(8L)).thenReturn(account);
        when(accounts.update(isNull(), any())).thenReturn(1);

        MerchantAccount result = transaction.commit(8L, 9L, 10L, "event-1", "trace-1");

        assertSame(account, result);
        assertEquals(10L, result.getAvatarMediaId());
        assertEquals(5, result.getVersion());
        verify(accounts).update(isNull(), any());
        verify(changes).append("event-1", 8L, 10L, 9L, 5, "trace-1");
    }

    @Test
    void committedReplayRequiresMatchingRecoveryFact() {
        MerchantAccount account = new MerchantAccount().setId(8L).setAvatarMediaId(10L).setVersion(5);
        when(accounts.selectByIdForUpdate(8L)).thenReturn(account);
        when(changes.find("event-1", 8L, 10L)).thenReturn(Optional.of(
                new MerchantAvatarChangeStore.AvatarChange(10L, 9L)));

        assertSame(account, transaction.commit(8L, 9L, 10L, "event-1", "trace-1"));
        verify(accounts, never()).update(any(), any());
        verify(changes, never()).append(anyString(), anyLong(), anyLong(), any(), anyLong(), anyString());
    }

    @Test
    void changedPreviousAvatarConflictsWithoutWriting() {
        MerchantAccount account = new MerchantAccount().setId(8L).setAvatarMediaId(11L).setVersion(5);
        when(accounts.selectByIdForUpdate(8L)).thenReturn(account);

        BusinessException error = assertThrows(BusinessException.class,
                () -> transaction.commit(8L, 9L, 10L, "event-1", "trace-1"));

        assertEquals("MERCHANT_ACCOUNT_CONFLICT", error.code());
        verify(accounts, never()).update(any(), any());
        verifyNoInteractions(changes);
    }
}
