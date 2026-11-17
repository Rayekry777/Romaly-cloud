package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationReviewAuditGateway;
import com.roamly.merchant.transaction.AdminShopGovernanceTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.dto.ShopGovernanceDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import com.roamly.clients.identity.IdentityClient;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.*;

class AdminShopGovernanceServiceImplTest {
    private ShopMapper shops;
    private MerchantAccountMapper accounts;
    private MerchantApplicationMapper applications;
    private ShopTypeMapper types;
    private CityMapper cities;
    private AdminShopGovernanceTransaction transaction;
    private MerchantAuthService auth;
    private ApplicationReviewAuditGateway audit;
    private IdentityClient identity;
    private AdminShopGovernanceServiceImpl service;
    private final AdminAuthority governor=new AdminAuthority("7","SUPER_ADMIN",List.of("SHOP_GOVERN"));

    @BeforeEach void setUp() {
        shops=mock(ShopMapper.class);accounts=mock(MerchantAccountMapper.class);
        applications=mock(MerchantApplicationMapper.class);types=mock(ShopTypeMapper.class);cities=mock(CityMapper.class);
        transaction=mock(AdminShopGovernanceTransaction.class);auth=mock(MerchantAuthService.class);
        audit=mock(ApplicationReviewAuditGateway.class);identity=mock(IdentityClient.class);
        HttpServletRequest request=mock(HttpServletRequest.class);when(request.getHeader(anyString())).thenReturn(null);
        service=new AdminShopGovernanceServiceImpl(shops,accounts,applications,types,cities,
            transaction,auth,audit,identity,request);
    }

    @Test void listAggregatesTenantMasksPhoneAndPreservesCounts() {
        Shop shop=shop("ACTIVE",2);MerchantAccount tenant=account(8L,"TENANT","ACTIVE","13900000001");
        MerchantAccount manager=account(9L,"MANAGER","ACTIVE","13900000002");
        MerchantAccount disabled=account(10L,"VERIFIER","DISABLED","13900000003");
        ShopType child=new ShopType();child.setId(101L);child.setParentId(100L);child.setName("咖啡");
        ShopType parent=new ShopType();parent.setId(100L);parent.setName("美食");
        City city=new City();city.setCode("330100");city.setName("杭州");
        when(shops.countForAdmin("ACTIVE","330100",100L,"门店")).thenReturn(1L);
        when(shops.selectForAdmin("ACTIVE","330100",100L,"门店",0,20)).thenReturn(List.of(shop));
        when(accounts.selectList(any())).thenReturn(List.of(tenant,manager,disabled));
        when(types.selectBatchIds(any())).thenReturn(List.of(child),List.of(parent));
        when(cities.selectList(any())).thenReturn(List.of(city));

        var result=service.list(governor,ShopStatus.ACTIVE," 330100 ",100L," 门店 ",1,20);

        var item=result.items().getFirst();assertEquals("139****0001",item.tenantPhoneMasked());
        assertEquals("美食 / 咖啡",item.shopTypeName());assertEquals(3,item.accountTotal());
        assertEquals(2,item.activeAccountCount());assertEquals(1,item.disabledAccountCount());
    }

    @Test void suspensionTrimsReasonAndRepairsPostCommitEffectsOnReplay() {
        Shop suspended=shop("SUSPENDED",3).setStatusChangedByAdminId(7L)
            .setStatusCommandType("SUSPENSION").setUpdateTime(LocalDateTime.now());
        when(transaction.govern(eq(30L),eq("govern-key"),anyString(),eq(2),eq("违规经营"),eq(7L),
            eq(ShopGovernanceCommandType.SUSPENSION),anyString())).thenReturn(
                new AdminShopGovernanceTransaction.GovernanceCommit(suspended,List.of(8L,9L),2,true));
        when(identity.adminSummary(eq("7"),anyString(),anyString()))
            .thenReturn(new AdminSummary("7","平台管理员","SUPER_ADMIN","ACTIVE"));

        var result=service.suspend(governor,"30","govern-key",new ShopGovernanceDTO(2," 违规经营 "));

        assertEquals(ShopStatus.SUSPENDED,result.status());assertEquals("违规经营",result.reason());
        assertEquals("平台管理员",result.operatedByAdminName());
        verify(auth).invalidateAllSessions(List.of(8L,9L));
        verify(audit).recordShopGovernance(eq("7"),eq("30"),eq("SHOP_SUSPENDED"),
            eq("govern-key"),contains("affectedAccounts=2"));
    }

    @Test void missingAuthorityFailsBeforeDatabaseOrRemoteCalls() {
        BusinessException error=assertThrows(BusinessException.class,()->service.list(
            new AdminAuthority("7","FINANCE",List.of()),null,null,null,null,1,20));
        assertEquals("ADMIN_FORBIDDEN",error.code());verifyNoInteractions(shops,identity,audit,transaction);
    }

    private Shop shop(String status,int version) {
        return new Shop().setId(30L).setName("门店").setTypeId(101L).setCityCode("330100")
            .setAddress("地址").setStatus(status).setVersion(version).setActivatedAt(LocalDateTime.now())
            .setUpdateTime(LocalDateTime.now());
    }
    private MerchantAccount account(Long id,String role,String status,String phone) {
        return new MerchantAccount().setId(id).setShopId(30L).setRole(role).setStatus(status)
            .setPhone(phone).setNickname(role);
    }
}
