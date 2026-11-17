package com.roamly.merchant.transaction;

import com.roamly.merchant.event.MerchantRealtimeEventStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.entity.District;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.DistrictMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class AdminMerchantApplicationReviewTransactionTest {
    private MerchantApplicationMapper applications;
    private MerchantAccountMapper accounts;
    private ShopMapper shops;
    private DistrictMapper districts;
    private MerchantRealtimeEventStore realtimeEvents;
    private MerchantDiscoveryEventStore discoveryEvents;
    private AdminMerchantApplicationReviewTransaction transaction;

    @BeforeEach void setUp() {
        applications=mock(MerchantApplicationMapper.class);accounts=mock(MerchantAccountMapper.class);
        shops=mock(ShopMapper.class);districts=mock(DistrictMapper.class);
        realtimeEvents=mock(MerchantRealtimeEventStore.class);
        discoveryEvents=mock(MerchantDiscoveryEventStore.class);
        transaction=new AdminMerchantApplicationReviewTransaction(applications,accounts,shops,districts,
            realtimeEvents,discoveryEvents);
    }

    @Test void approvalCreatesMappedShopAndAdvancesBothRows() {
        MerchantApplication pending=application("PENDING",1);
        MerchantApplication approved=application("APPROVED",2).setReviewDecision("APPROVAL")
            .setReviewerAdminId(7L).setApprovedShopId(30L).setReviewedAt(LocalDateTime.now());
        District district=new District();district.setCode("330106");
        when(applications.selectByIdForUpdate(20L)).thenReturn(pending);
        when(districts.selectOne(any())).thenReturn(district);
        when(shops.insert(any(Shop.class))).thenAnswer(invocation->{invocation.<Shop>getArgument(0).setId(30L);return 1;});
        when(applications.update(isNull(),any())).thenReturn(1);
        when(accounts.update(isNull(),any())).thenReturn(1);
        when(applications.selectById(20L)).thenReturn(approved);

        var result=transaction.approve(20L,"review-key-1","fingerprint",1,7L,"request-1");

        assertEquals(30L,result.shop().getId());
        ArgumentCaptor<Shop> shop=ArgumentCaptor.forClass(Shop.class);verify(shops).insert(shop.capture());
        assertEquals(101L,shop.getValue().getTypeId());assertEquals("330106",shop.getValue().getDistrictCode());
        assertEquals("09:00-18:00",shop.getValue().getOpenHours());assertEquals("ACTIVE",shop.getValue().getStatus());
        assertEquals(1L,shop.getValue().getDiscoveryVersion());
        verify(applications).update(isNull(),any());verify(accounts).update(isNull(),any());
        verify(realtimeEvents).appendApplicationDecision(approved,30L,"review-key-1","request-1");
        verify(discoveryEvents).appendShopChanged(30L,"request-1");
    }

    @Test void exactReplayDoesNotWriteAgain() {
        MerchantApplication approved=application("APPROVED",2).setReviewDecision("APPROVAL")
            .setReviewIdempotencyKey("review-key-1").setReviewRequestFingerprint("fingerprint")
            .setReviewerAdminId(7L).setApprovedShopId(30L);
        Shop shop=new Shop().setId(30L);when(applications.selectByIdForUpdate(20L)).thenReturn(approved);
        when(shops.selectById(30L)).thenReturn(shop);

        var result=transaction.approve(20L,"review-key-1","fingerprint",1,7L,"request-1");

        assertSame(shop,result.shop());verify(shops,never()).insert(any(Shop.class));
        verify(applications,never()).update(any(),any());verify(accounts,never()).update(any(),any());
        verifyNoInteractions(realtimeEvents,discoveryEvents);
    }

    @Test void sameKeyDifferentFingerprintConflictsBeforeWrites() {
        MerchantApplication approved=application("APPROVED",2).setReviewDecision("APPROVAL")
            .setReviewIdempotencyKey("review-key-1").setReviewRequestFingerprint("original");
        when(applications.selectByIdForUpdate(20L)).thenReturn(approved);
        BusinessException error=assertThrows(BusinessException.class,()->
            transaction.approve(20L,"review-key-1","different",1,7L,"request-1"));
        assertEquals("MERCHANT_APPLICATION_REVIEW_IDEMPOTENCY_CONFLICT",error.code());
        verifyNoInteractions(accounts,districts);verify(shops,never()).insert(any(Shop.class));
    }

    @Test void rejectionAdvancesApplicationAndAccountWithoutShop() {
        MerchantApplication pending=application("PENDING",1);
        MerchantApplication rejected=application("REJECTED",2).setReviewDecision("REJECTION")
            .setReviewerAdminId(7L).setRejectionReason("资料不清晰");
        when(applications.selectByIdForUpdate(20L)).thenReturn(pending);
        when(applications.update(isNull(),any())).thenReturn(1);when(accounts.update(isNull(),any())).thenReturn(1);
        when(applications.selectById(20L)).thenReturn(rejected);

        var result=transaction.reject(20L,"review-key-2","fingerprint",1,"资料不清晰",7L,"request-2");

        assertNull(result.shop());verifyNoInteractions(districts);verify(shops,never()).insert(any(Shop.class));
        verify(applications).update(isNull(),any());verify(accounts).update(isNull(),any());
        verify(realtimeEvents).appendApplicationDecision(rejected,null,"review-key-2","request-2");
    }

    private MerchantApplication application(String status,int version) {
        return new MerchantApplication().setId(20L).setMerchantAccountId(8L).setStatus(status)
            .setShopName("门店").setLicenseNumber("LICENSE").setLegalRepresentative("法人")
            .setContactName("联系人").setContactPhone("13900000003").setShopTypeId(101L)
            .setCityCode("330100").setDistrict("西湖区").setAddress("地址")
            .setLongitude(new BigDecimal("120.1")).setLatitude(new BigDecimal("30.1"))
            .setBusinessHoursJson("[{\"dayOfWeek\":\"MONDAY\",\"closed\":false,\"periods\":[{\"open\":\"09:00\",\"close\":\"18:00\"}]}]")
            .setLicenseMediaId(9L).setGalleryMediaIdsJson("[]").setSettlementAccountName("户名")
            .setSettlementBankName("银行").setSettlementAccountSuffix("1234").setVersion(version);
    }
}
