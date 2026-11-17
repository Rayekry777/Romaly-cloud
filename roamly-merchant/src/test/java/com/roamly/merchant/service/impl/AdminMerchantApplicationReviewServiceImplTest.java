package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.client.ApplicationReviewAuditGateway;
import com.roamly.merchant.transaction.AdminMerchantApplicationReviewTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.dto.MerchantApplicationApprovalDTO;
import com.roamly.merchant.dto.MerchantApplicationRejectionDTO;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.clients.identity.IdentityClient;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.*;

class AdminMerchantApplicationReviewServiceImplTest {
    private MerchantApplicationMapper applications;
    private ApplicationMediaGateway media;
    private AdminMerchantApplicationReviewTransaction transaction;
    private MerchantAuthService auth;
    private ApplicationReviewAuditGateway audit;
    private IdentityClient identity;
    private AdminMerchantApplicationReviewServiceImpl service;
    private final AdminAuthority reviewer=new AdminAuthority("7","MERCHANT_REVIEWER",List.of("MERCHANT_APPLICATION_REVIEW"));

    @BeforeEach void setUp() {
        applications=mock(MerchantApplicationMapper.class);media=mock(ApplicationMediaGateway.class);
        transaction=mock(AdminMerchantApplicationReviewTransaction.class);auth=mock(MerchantAuthService.class);
        audit=mock(ApplicationReviewAuditGateway.class);identity=mock(IdentityClient.class);
        HttpServletRequest request=mock(HttpServletRequest.class);when(request.getHeader(anyString())).thenReturn(null);
        service=new AdminMerchantApplicationReviewServiceImpl(applications,media,transaction,auth,audit,identity,request);
    }

    @Test void approvalValidatesMediaThenFinishesCommittedFacts() {
        MerchantApplication pending=application("PENDING",1),approved=application("APPROVED",2)
            .setReviewDecision("APPROVAL").setReviewerAdminId(7L).setReviewedAt(LocalDateTime.now()).setApprovedShopId(30L);
        Shop shop=new Shop().setId(30L).setName("门店").setStatus("ACTIVE").setAddress("地址");
        when(applications.selectById(20L)).thenReturn(pending);
        when(media.snapshot(any())).thenReturn(new ApplicationMediaSnapshot(List.of()));
        when(transaction.approve(eq(20L),eq("review-key-1"),anyString(),eq(1),eq(7L),anyString()))
            .thenReturn(new AdminMerchantApplicationReviewTransaction.ReviewCommit(approved,shop,8L));
        when(identity.adminSummary(eq("7"),anyString(),anyString()))
            .thenReturn(new AdminSummary("7","审核员","MERCHANT_REVIEWER","ACTIVE"));

        var result=service.approve(reviewer,"20","review-key-1",new MerchantApplicationApprovalDTO(1));

        assertEquals(MerchantApplicationStatus.APPROVED,result.status());assertEquals("30",result.shop().id());
        assertEquals("审核员",result.reviewerDisplayName());
        verify(media).snapshot(argThat(value->value.applicationId().equals("20")&&value.licenseMediaId().equals("9")));
        verify(auth).invalidateAllSessions(List.of(8L));
        verify(audit).recordDecision(eq("7"),eq("20"),eq("MERCHANT_APPLICATION_APPROVED"),
            eq("review-key-1"),contains("version=1->2"));
    }

    @Test void terminalReplaySkipsMediaAndStillRepairsPostCommitEffects() {
        MerchantApplication approved=application("APPROVED",2).setReviewDecision("APPROVAL")
            .setReviewerAdminId(7L).setReviewedAt(LocalDateTime.now()).setApprovedShopId(30L);
        Shop shop=new Shop().setId(30L).setName("门店").setStatus("ACTIVE").setAddress("地址");
        when(applications.selectById(20L)).thenReturn(approved);
        when(transaction.approve(eq(20L),eq("review-key-1"),anyString(),eq(1),eq(7L),anyString()))
            .thenReturn(new AdminMerchantApplicationReviewTransaction.ReviewCommit(approved,shop,8L));
        when(identity.adminSummary(anyString(),anyString(),anyString()))
            .thenReturn(new AdminSummary("7","审核员","MERCHANT_REVIEWER","ACTIVE"));

        service.approve(reviewer,"20","review-key-1",new MerchantApplicationApprovalDTO(1));

        verifyNoInteractions(media);verify(auth).invalidateAllSessions(List.of(8L));
        verify(audit).recordDecision(anyString(),anyString(),anyString(),anyString(),anyString());
    }

    @Test void staleApprovalFailsBeforeRemoteMediaOrTransaction() {
        when(applications.selectById(20L)).thenReturn(application("PENDING",2));
        BusinessException error=assertThrows(BusinessException.class,()->
            service.approve(reviewer,"20","review-key-1",new MerchantApplicationApprovalDTO(1)));
        assertEquals("MERCHANT_APPLICATION_REVIEW_VERSION_CONFLICT",error.code());
        verifyNoInteractions(media,transaction,audit,auth);
    }

    @Test void rejectionTrimsReasonAndUsesCommittedReviewer() {
        MerchantApplication rejected=application("REJECTED",2).setReviewDecision("REJECTION")
            .setReviewerAdminId(7L).setReviewedAt(LocalDateTime.now()).setRejectionReason("资料不清晰");
        when(transaction.reject(eq(20L),eq("review-key-2"),anyString(),eq(1),eq("资料不清晰"),eq(7L),anyString()))
            .thenReturn(new AdminMerchantApplicationReviewTransaction.ReviewCommit(rejected,null,8L));
        when(identity.adminSummary(anyString(),anyString(),anyString()))
            .thenReturn(new AdminSummary("7","审核员","MERCHANT_REVIEWER","ACTIVE"));

        var result=service.reject(reviewer,"20","review-key-2",
            new MerchantApplicationRejectionDTO(1," 资料不清晰 "));

        assertEquals(MerchantApplicationStatus.REJECTED,result.status());assertNull(result.shop());
        verify(audit).recordDecision(eq("7"),eq("20"),eq("MERCHANT_APPLICATION_REJECTED"),
            eq("review-key-2"),contains("reason=资料不清晰"));
    }

    private MerchantApplication application(String status,int version) {
        return new MerchantApplication().setId(20L).setMerchantAccountId(8L).setStatus(status)
            .setShopName("门店").setLicenseNumber("LICENSE").setLegalRepresentative("法人")
            .setContactName("联系人").setContactPhone("13900000003").setShopTypeId(101L)
            .setCityCode("330100").setDistrict("西湖区").setAddress("地址")
            .setLongitude(new BigDecimal("120.1")).setLatitude(new BigDecimal("30.1"))
            .setBusinessHoursJson("[]").setLicenseMediaId(9L).setGalleryMediaIdsJson("[]")
            .setSettlementAccountName("户名").setSettlementBankName("银行")
            .setSettlementAccountSuffix("1234").setVersion(version);
    }
}
