package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.ApplicationSubmissionRecoveryStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.merchant.dto.MerchantApplicationSaveDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.District;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.DistrictMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MerchantApplicationServiceImplTest {
    private MerchantAuthService auth;
    private ApplicationMediaGateway media;
    private MerchantApplicationMapper applications;
    private MerchantAccountMapper accounts;
    private CityMapper cities;
    private DistrictMapper districts;
    private ShopTypeMapper types;
    private ApplicationSubmissionRecoveryStore submissionRecovery;
    private MerchantApplicationServiceImpl service;
    private MerchantAccount account;

    @BeforeEach
    void setUp() {
        auth = mock(MerchantAuthService.class);
        media = mock(ApplicationMediaGateway.class);
        applications = mock(MerchantApplicationMapper.class);
        accounts = mock(MerchantAccountMapper.class);
        cities = mock(CityMapper.class);
        districts = mock(DistrictMapper.class);
        types = mock(ShopTypeMapper.class);
        submissionRecovery = mock(ApplicationSubmissionRecoveryStore.class);
        service = new MerchantApplicationServiceImpl(auth, media, applications, accounts, cities, districts, types,
                submissionRecovery);
        account = new MerchantAccount().setId(8L).setRole(MerchantRole.VISITOR.name())
                .setStatus(MerchantAccountStatus.NOT_APPLIED.name()).setVersion(0);
        when(auth.requireCurrentAccount()).thenReturn(account);
        when(accounts.selectByIdForUpdate(8L)).thenReturn(account);
        when(cities.selectOne(any())).thenReturn(new City());
        when(districts.selectOne(any())).thenReturn(new District());
        when(types.selectById(101L)).thenReturn(new ShopType() {{ setId(101L); setParentId(1L); }});
        when(submissionRecovery.prepare(any(), any(), any(), any(), any(), any())).thenReturn(
                new ApplicationSubmissionRecoveryStore.PreparedIntent("event-1", "f".repeat(64)));
    }

    @Test
    void createsDraftOnlyAfterPlatformRenewalSucceeds() {
        when(applications.selectOne(any())).thenReturn(null);
        when(applications.insert(any(MerchantApplication.class))).thenAnswer(invocation -> {
            MerchantApplication value = invocation.getArgument(0);
            value.setId(20L).setCreateTime(LocalDateTime.now()).setUpdateTime(LocalDateTime.now());
            return 1;
        });
        when(applications.selectById(20L)).thenAnswer(invocation -> inserted());
        when(media.renew(any(), any())).thenReturn(mediaSnapshot());

        var result = service.saveDraft(draft(0));

        assertEquals("20", result.id());
        assertEquals(MerchantApplicationStatus.DRAFT, result.status());
        assertEquals("9", result.licenseMedia().id());
        var command = ArgumentCaptor.forClass(ApplicationMediaCommand.class);
        verify(media).renew(org.mockito.ArgumentMatchers.eq("application-renew:20:0"), command.capture());
        assertEquals("8", command.getValue().merchantAccountId());
        assertEquals(List.of("10"), command.getValue().galleryMediaIds());
    }

    @Test
    void staleDraftVersionNeverCallsPlatform() {
        MerchantApplication existing = inserted();
        when(applications.selectOne(any())).thenReturn(existing);
        when(applications.update(any(), any())).thenReturn(0);

        BusinessException error = assertThrows(BusinessException.class, () -> service.saveDraft(draft(0)));

        assertEquals("MERCHANT_APPLICATION_VERSION_CONFLICT", error.code());
        verify(media, never()).renew(any(), any());
    }

    @Test
    void submissionBindsBeforeBothMerchantStateUpdatesAndReturnsPending() {
        MerchantApplication draft = completeApplication();
        MerchantApplication pending = completeApplication().setStatus(MerchantApplicationStatus.PENDING.name())
                .setSubmissionIdempotencyKey("submit-key-0001").setVersion(2).setSubmittedAt(LocalDateTime.now());
        when(applications.selectByAccountForUpdate(8L)).thenReturn(draft);
        when(applications.update(any(), any())).thenReturn(1);
        when(accounts.update(any(), any())).thenReturn(1);
        when(applications.selectById(20L)).thenReturn(pending);
        when(media.bind(any(), any())).thenReturn(mediaSnapshot());

        var result = service.submit("submit-key-0001");

        assertEquals(MerchantApplicationStatus.PENDING, result.status());
        verify(media).bind(any(), any());
        verify(applications).update(any(), any());
        verify(accounts).update(any(), any());
        verify(submissionRecovery).confirm("event-1", "f".repeat(64));
    }

    @Test
    void platformFailureLeavesMerchantMutationUnattempted() {
        when(applications.selectByAccountForUpdate(8L)).thenReturn(completeApplication());
        when(media.bind(any(), any())).thenThrow(
                new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "经营媒体服务暂不可用"));

        BusinessException error = assertThrows(BusinessException.class, () -> service.submit("submit-key-0001"));

        assertEquals("PLATFORM_MEDIA_SERVICE_UNAVAILABLE", error.code());
        verify(applications, never()).update(any(), any());
        verify(accounts, never()).update(any(), any());
        verify(submissionRecovery, never()).cancel(any(), any());
    }

    @Test
    void submittedApplicationRejectsDifferentIdempotencyKeyBeforeMediaCall() {
        MerchantApplication pending = completeApplication().setStatus(MerchantApplicationStatus.PENDING.name())
                .setSubmissionIdempotencyKey("submit-key-0001");
        when(applications.selectByAccountForUpdate(8L)).thenReturn(pending);

        BusinessException error = assertThrows(BusinessException.class, () -> service.submit("submit-key-0002"));

        assertEquals("MERCHANT_APPLICATION_IDEMPOTENCY_CONFLICT", error.code());
        verify(media, never()).bind(any(), any());
        verify(media, never()).snapshot(any());
    }

    private MerchantApplicationSaveDTO draft(int version) {
        return new MerchantApplicationSaveDTO(version, "对齐门店", "91330100TEST", "测试法人", "测试联系人",
                "13900000008", "101", "330100", "西湖区", "北山街1号",
                new BigDecimal("120.155100"), new BigDecimal("30.274100"), List.of(),
                "9", List.of("10"), "测试户名", "测试银行", "1234");
    }

    private MerchantApplication inserted() {
        return new MerchantApplication().setId(20L).setMerchantAccountId(8L)
                .setStatus(MerchantApplicationStatus.DRAFT.name()).setShopName("对齐门店")
                .setLicenseNumber("91330100TEST").setLegalRepresentative("测试法人")
                .setContactName("测试联系人").setContactPhone("13900000008").setShopTypeId(101L)
                .setCityCode("330100").setDistrict("西湖区").setAddress("北山街1号")
                .setLongitude(new BigDecimal("120.155100")).setLatitude(new BigDecimal("30.274100"))
                .setBusinessHoursJson("[]").setLicenseMediaId(9L).setGalleryMediaIdsJson("[10]")
                .setSettlementAccountName("测试户名").setSettlementBankName("测试银行")
                .setSettlementAccountSuffix("1234").setVersion(0)
                .setCreateTime(LocalDateTime.now()).setUpdateTime(LocalDateTime.now());
    }

    private MerchantApplication completeApplication() {
        String hours = "[" + String.join(",", List.of(
                day("MONDAY"), day("TUESDAY"), day("WEDNESDAY"), day("THURSDAY"),
                day("FRIDAY"), day("SATURDAY"), day("SUNDAY"))) + "]";
        return inserted().setBusinessHoursJson(hours).setVersion(1);
    }

    private String day(String name) {
        return "{\"dayOfWeek\":\"" + name + "\",\"closed\":false,\"periods\":[{\"open\":\"09:00\",\"close\":\"21:00\"}]}";
    }

    private ApplicationMediaSnapshot mediaSnapshot() {
        return new ApplicationMediaSnapshot(List.of(
                new BusinessMediaSummary("9", "LICENSE", "营业执照", "license.png", "image/png",
                        10, 320, 320, "/v1/merchant/business-media/images/9/content", LocalDateTime.now().plusHours(1)),
                new BusinessMediaSummary("10", "GALLERY", "经营图片", "gallery.png", "image/png",
                        10, 320, 320, "/v1/merchant/business-media/images/10/content", LocalDateTime.now().plusHours(1))));
    }
}
