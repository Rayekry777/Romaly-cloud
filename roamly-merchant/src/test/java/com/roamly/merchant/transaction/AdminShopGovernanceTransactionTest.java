package com.roamly.merchant.transaction;

import com.roamly.merchant.event.MerchantRealtimeEventStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class AdminShopGovernanceTransactionTest {
    private ShopMapper shops;
    private MerchantAccountMapper accounts;
    private MerchantRealtimeEventStore realtimeEvents;
    private MerchantDiscoveryEventStore discoveryEvents;
    private AdminShopGovernanceTransaction transaction;

    @BeforeEach void setUp() {
        shops=mock(ShopMapper.class);accounts=mock(MerchantAccountMapper.class);
        realtimeEvents=mock(MerchantRealtimeEventStore.class);
        discoveryEvents=mock(MerchantDiscoveryEventStore.class);
        transaction=new AdminShopGovernanceTransaction(shops,accounts,realtimeEvents,discoveryEvents);
    }

    @Test void suspensionAtomicallyAdvancesShopAndActiveAccounts() {
        Shop active=shop("ACTIVE",2),suspended=shop("SUSPENDED",3).setStatusChangedByAdminId(7L)
            .setStatusCommandType("SUSPENSION").setUpdateTime(LocalDateTime.now());
        when(shops.selectByIdForUpdate(30L)).thenReturn(active);
        when(accounts.selectByShopAndStatusForUpdate(30L,"ACTIVE")).thenReturn(List.of(account(8L),account(9L)));
        when(shops.update(isNull(),any())).thenReturn(1);when(accounts.update(isNull(),any())).thenReturn(2);
        when(shops.selectById(30L)).thenReturn(suspended);

        var result=transaction.govern(30L,"govern-key","fingerprint",2,"违规经营",7L,
            ShopGovernanceCommandType.SUSPENSION,"request-1");

        assertEquals(List.of(8L,9L),result.accountIds());assertEquals(2,result.affectedAccountCount());
        assertFalse(result.replay());assertEquals("SUSPENDED",result.shop().getStatus());
        verify(accounts).update(isNull(),any());verify(shops).update(isNull(),any());
        verify(realtimeEvents).appendShopGovernance(suspended,ShopGovernanceCommandType.SUSPENSION,
            "govern-key","request-1");
        verify(discoveryEvents).appendShopChanged(30L,"request-1");
    }

    @Test void activationOnlyLocksShopSuspensionAccountsAndExplicitlyClearsDisablement() {
        Shop suspended=shop("SUSPENDED",3),active=shop("ACTIVE",4).setStatusChangedByAdminId(7L)
            .setStatusCommandType("ACTIVATION").setUpdateTime(LocalDateTime.now());
        when(shops.selectByIdForUpdate(30L)).thenReturn(suspended);
        when(accounts.selectByShopStatusAndDisabledSourceForUpdate(30L,"DISABLED","SHOP_SUSPENSION"))
            .thenReturn(List.of(account(8L),account(9L)));
        when(shops.update(isNull(),any())).thenReturn(1);when(accounts.update(isNull(),any())).thenReturn(2);
        when(shops.selectById(30L)).thenReturn(active);

        var result=transaction.govern(30L,"govern-key","fingerprint",3,"复核通过",7L,
            ShopGovernanceCommandType.ACTIVATION,"request-2");

        assertEquals(2,result.affectedAccountCount());
        @SuppressWarnings("rawtypes") ArgumentCaptor<Wrapper> captor=ArgumentCaptor.forClass(Wrapper.class);
        verify(accounts).update(isNull(),captor.capture());
        String sql=((UpdateWrapper<?>)captor.getValue()).getSqlSet();
        assertTrue(sql.contains("disabled_source"));assertTrue(sql.contains("disabled_reason"));
        assertTrue(sql.contains("disabled_at"));
        verify(realtimeEvents).appendShopGovernance(active,ShopGovernanceCommandType.ACTIVATION,
            "govern-key","request-2");
    }

    @Test void exactReplayDoesNotWriteAndReturnsCurrentGovernedCount() {
        Shop suspended=shop("SUSPENDED",3).setStatusIdempotencyKey("govern-key")
            .setStatusRequestFingerprint("fingerprint").setStatusCommandType("SUSPENSION");
        when(shops.selectByIdForUpdate(30L)).thenReturn(suspended);
        when(accounts.selectList(any())).thenReturn(List.of(account(8L),account(9L)));

        var result=transaction.govern(30L,"govern-key","fingerprint",2,"违规经营",7L,
            ShopGovernanceCommandType.SUSPENSION,"request-1");

        assertTrue(result.replay());assertEquals(2,result.affectedAccountCount());
        verify(shops,never()).update(any(),any());verify(accounts,never()).update(any(),any());
        verifyNoInteractions(realtimeEvents,discoveryEvents);
    }

    @Test void sameKeyDifferentFingerprintConflictsBeforeWrites() {
        Shop suspended=shop("SUSPENDED",3).setStatusIdempotencyKey("govern-key")
            .setStatusRequestFingerprint("original").setStatusCommandType("SUSPENSION");
        when(shops.selectByIdForUpdate(30L)).thenReturn(suspended);
        BusinessException error=assertThrows(BusinessException.class,()->transaction.govern(30L,
            "govern-key","different",2,"违规经营",7L,ShopGovernanceCommandType.SUSPENSION,"request-1"));
        assertEquals("SHOP_GOVERNANCE_IDEMPOTENCY_CONFLICT",error.code());verifyNoInteractions(accounts);
    }

    private Shop shop(String status,int version) {
        return new Shop().setId(30L).setName("门店").setStatus(status).setVersion(version);
    }
    private MerchantAccount account(Long id) {
        return new MerchantAccount().setId(id).setShopId(30L);
    }
}
