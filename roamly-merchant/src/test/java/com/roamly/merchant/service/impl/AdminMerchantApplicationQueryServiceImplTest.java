package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.client.ApplicationReviewAuditGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.clients.identity.IdentityClient;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AdminMerchantApplicationQueryServiceImplTest {
    private MerchantApplicationMapper applications;
    private ShopTypeMapper types;
    private CityMapper cities;
    private ApplicationMediaGateway media;
    private IdentityClient identity;
    private ApplicationReviewAuditGateway audit;
    private AdminMerchantApplicationQueryServiceImpl service;
    private final AdminAuthority reviewer=new AdminAuthority("7","MERCHANT_REVIEWER",List.of("MERCHANT_APPLICATION_REVIEW"));

    @BeforeEach void setUp() {
        applications=mock(MerchantApplicationMapper.class);types=mock(ShopTypeMapper.class);
        cities=mock(CityMapper.class);media=mock(ApplicationMediaGateway.class);
        identity=mock(IdentityClient.class);audit=mock(ApplicationReviewAuditGateway.class);
        HttpServletRequest request=mock(HttpServletRequest.class);
        when(request.getHeader(anyString())).thenReturn(null);
        service=new AdminMerchantApplicationQueryServiceImpl(applications,types,cities,media,identity,audit,request);
    }

    @Test void listKeepsParentCategoryAndMasksPhone() {
        MerchantApplication value=application();
        ShopType root=type(1L,null,"美食"),child=type(101L,1L,"咖啡");
        City city=new City();city.setCode("330100");city.setName("杭州");
        when(applications.countForAdmin("PENDING","330100",1L,"13900000003",null,null)).thenReturn(1L);
        when(applications.selectForAdmin("PENDING","330100",1L,"13900000003",null,null,0L,20)).thenReturn(List.of(value));
        when(types.selectBatchIds(any())).thenReturn(List.of(child),List.of(root));
        when(cities.selectList(any())).thenReturn(List.of(city));

        var page=service.list(reviewer,MerchantApplicationStatus.PENDING," 330100 ",1L,
            " 13900000003 ",null,null,1,20);

        assertEquals(1,page.total());assertEquals("139****0003",page.items().getFirst().contactPhoneMasked());
        assertEquals("美食 / 咖啡",page.items().getFirst().shopTypeName());
        assertEquals("杭州",page.items().getFirst().cityName());
    }

    @Test void emptyFarPageDoesNotRunDataQuery() {
        when(applications.countForAdmin(null,null,null,null,null,null)).thenReturn(3L);
        var result=service.list(reviewer,null,null,null,null,null,null,Integer.MAX_VALUE,100);
        assertTrue(result.items().isEmpty());assertEquals(3,result.total());
        verify(applications,never()).selectForAdmin(any(),any(),any(),any(),any(),any(),anyLong(),anyInt());
    }

    @Test void invalidRangeFailsBeforeDatabaseRead() {
        BusinessException error=assertThrows(BusinessException.class,()->service.list(reviewer,null,null,null,null,
            LocalDateTime.of(2026,9,5,0,0),LocalDateTime.of(2026,9,4,0,0),1,20));
        assertEquals("INVALID_ARGUMENT",error.code());verifyNoInteractions(applications);
    }

    @Test void detailUsesAuthorityMediaReviewerSummaryAndAudit() {
        MerchantApplication value=application().setStatus("APPROVED").setReviewDecision("APPROVAL")
            .setReviewerAdminId(8L).setReviewedAt(LocalDateTime.now()).setApprovedShopId(30L);
        when(applications.selectById(20L)).thenReturn(value);
        when(types.selectById(101L)).thenReturn(type(101L,1L,"咖啡"));
        when(types.selectById(1L)).thenReturn(type(1L,null,"美食"));
        City city=new City();city.setName("杭州");when(cities.selectOne(any())).thenReturn(city);
        when(media.snapshot(any())).thenReturn(new ApplicationMediaSnapshot(List.of(
            new BusinessMediaSummary("9","LICENSE","营业执照","license.png","image/png",10,320,320,"ignored",null))));
        when(identity.adminSummary(eq("8"),anyString(),anyString()))
            .thenReturn(new AdminSummary("8","历史审核员","MERCHANT_REVIEWER","DISABLED"));

        var result=service.get(reviewer,"20");

        assertEquals("20",result.id());assertEquals("美食 / 咖啡",result.shopTypeName());
        assertEquals("历史审核员",result.review().reviewerDisplayName());
        assertEquals("/v1/admin/merchant-applications/20/media/9/content",result.licenseMedia().contentPath());
        verify(audit).recordSensitiveView("7","20");
    }

    @Test void missingApplicationNeverReadsOtherServicesOrWritesAudit() {
        BusinessException error=assertThrows(BusinessException.class,()->service.get(reviewer,"999"));
        assertEquals("MERCHANT_APPLICATION_NOT_FOUND",error.code());
        verifyNoInteractions(media,identity,audit);
    }

    @Test void readsApplicationOwnedMediaOnlyAfterApplicationExists() {
        when(applications.selectById(20L)).thenReturn(application());
        when(media.readContent("20","9"))
            .thenReturn(new ApplicationMediaGateway.MediaContent(new byte[] {1,2},"image/png","license.png"));

        var content=service.readMedia(reviewer,"20","9");

        assertArrayEquals(new byte[] {1,2},content.content());
        assertEquals("image/png",content.mimeType());
        verify(media).readContent("20","9");
    }

    @Test void missingApplicationDoesNotCallPlatformForMedia() {
        BusinessException error=assertThrows(BusinessException.class,()->service.readMedia(reviewer,"999","9"));
        assertEquals("MERCHANT_APPLICATION_NOT_FOUND",error.code());
        verifyNoInteractions(media);
    }

    private MerchantApplication application() {
        return new MerchantApplication().setId(20L).setMerchantAccountId(8L).setStatus("PENDING")
            .setShopName("门店").setLicenseNumber("LICENSE").setLegalRepresentative("法人")
            .setContactName("联系人").setContactPhone("13900000003").setShopTypeId(101L)
            .setCityCode("330100").setDistrict("西湖区").setAddress("地址")
            .setLongitude(new BigDecimal("120.1")).setLatitude(new BigDecimal("30.1"))
            .setBusinessHoursJson("[]").setLicenseMediaId(9L).setGalleryMediaIdsJson("[]")
            .setSettlementAccountName("户名").setSettlementBankName("银行").setSettlementAccountSuffix("1234")
            .setVersion(1).setSubmittedAt(LocalDateTime.now()).setCreateTime(LocalDateTime.now()).setUpdateTime(LocalDateTime.now());
    }
    private ShopType type(long id,Long parent,String name) {
        ShopType type=new ShopType();type.setId(id);type.setParentId(parent);type.setName(name);return type;
    }
}
