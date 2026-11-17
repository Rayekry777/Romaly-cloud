package com.roamly.identity.service;

import com.roamly.identity.client.IdentityProfileDependencies;

import com.roamly.identity.transaction.IdentityCityPreferenceTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.identity.dto.CityPreferenceUpdateDTO;
import com.roamly.identity.entity.User;
import com.roamly.identity.entity.UserProfile;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.mapper.UserProfileMapper;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.api.content.UserProfileCounts;
import com.roamly.api.merchant.EnabledCitySnapshot;
import com.roamly.clients.content.ContentUserProfileClient;
import com.roamly.clients.merchant.MerchantProfileCityClient;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.Map;

class IdentityProfileAlignmentTest {
    final UserMapper users=mock(UserMapper.class);
    final UserProfileMapper profiles=mock(UserProfileMapper.class);
    final ContentUserProfileClient content=mock(ContentUserProfileClient.class);
    final MerchantProfileCityClient cities=mock(MerchantProfileCityClient.class);
    final MockHttpServletRequest request=new MockHttpServletRequest();
    final IdentityProfileDependencies dependencies=new IdentityProfileDependencies(content,cities,request);
    final IdentityPublicProfileQueryService service=new IdentityPublicProfileQueryService(users,profiles,dependencies);
    @Test void missingUserIs404BeforeAnyAssociationOrRemoteRead() {
        var failure=assertThrows(BusinessException.class,()->service.read(1L)); assertEquals(404,failure.status()); assertEquals("USER_NOT_FOUND",failure.code());
        verifyNoInteractions(profiles,content,cities);
    }
    @Test void sevenPublicFieldsUseRawCurrentCountsAndDefaultUnknownGender() {
        var user=new User().setId(9007199254740993L).setNickName("公开昵称").setIcon("/media/user/avatar/1/a.png").setPhone("never-exposed").setPasswordHash("never-exposed");
        when(users.selectById(user.getId())).thenReturn(user);
        when(content.read(eq(user.getId().toString()),anyString(),anyString())).thenReturn(new UserProfileCounts(user.getId().toString(),2L,3L,4L));
        for(String gender:new String[]{null,"UNKNOWN","FEMALE"}) {
            when(profiles.selectById(user.getId())).thenReturn(new UserProfile().setUserId(user.getId()).setGender(gender));
            var result=service.read(user.getId()); assertEquals(user.getId().toString(),result.id()); assertEquals(2L,result.followee()); assertEquals(3L,result.fans()); assertEquals(4L,result.postCount());
            assertEquals("FEMALE".equals(gender)?UserGender.FEMALE:UserGender.UNDISCLOSED,result.gender());
            assertEquals(7,result.getClass().getRecordComponents().length);
        }
        when(profiles.selectById(user.getId())).thenReturn(null); assertEquals(UserGender.UNDISCLOSED,service.read(user.getId()).gender());
    }
    @Test void countsFailureMissingAndWrongUserAre503WithoutPrivateDataFallback() {
        when(users.selectById(1L)).thenReturn(new User().setId(1L));
        for(var result:java.util.Arrays.asList(null,new UserProfileCounts("2",0L,0L,0L))) {
            doReturn(result).when(content).read(eq("1"),anyString(),anyString());
            var failure=assertThrows(BusinessException.class,()->service.read(1L)); assertEquals(503,failure.status()); assertEquals("CONTENT_PROFILE_SERVICE_UNAVAILABLE",failure.code());
        }
        doThrow(new IllegalStateException("unavailable")).when(content).read(eq("1"),anyString(),anyString());
        assertEquals(503,assertThrows(BusinessException.class,()->service.read(1L)).status());
        assertThrows(NullPointerException.class,()->new UserProfileCounts("1",null,0L,0L));
        assertThrows(IllegalArgumentException.class,()->new UserProfileCounts("1",0L,-1L,0L));
    }
    @Test void forwardedRequestContextNeverIncludesExternalAuthorization() {
        request.addHeader("Authorization","Bearer do-not-forward"); request.addHeader("TX_XID","do-not-forward"); request.addHeader("Idempotency-Key","do-not-forward");
        request.addHeader("X-Roamly-Request-Id","profile-1");request.addHeader("traceparent","00-12345678901234567890123456789012-1234567890123456-01");
        when(content.read(anyString(),anyString(),anyString())).thenReturn(new UserProfileCounts("1",0L,0L,0L));
        dependencies.counts(1L); verify(content).read("1","profile-1","00-12345678901234567890123456789012-1234567890123456-01");
    }
    @Test void cityAuthorityCompletesBeforeProfileTransactionAndDoesNotChangeCode() {
        var current=mock(CurrentUserProvider.class);var transaction=mock(IdentityCityPreferenceTransaction.class);
        when(cities.read(eq("Ab_9-x"),anyString(),anyString())).thenReturn(new EnabledCitySnapshot("Ab_9-x")); when(current.requireUserId()).thenReturn(7L);
        new IdentityCityPreferenceService(dependencies,current,transaction).update(new CityPreferenceUpdateDTO("Ab_9-x"));
        var order=inOrder(cities,current,transaction); order.verify(cities).read(eq("Ab_9-x"),anyString(),anyString()); order.verify(current).requireUserId(); order.verify(transaction).update(7L,"Ab_9-x");
    }
    @Test void cityFailureAndWrongReceiptDoNotReachCurrentOrProfileWrite() {
        var current=mock(CurrentUserProvider.class);var transaction=mock(IdentityCityPreferenceTransaction.class);
        var service=new IdentityCityPreferenceService(dependencies,current,transaction);
        doReturn(new EnabledCitySnapshot("other")).when(cities).read(anyString(),anyString(),anyString());
        assertEquals(503,assertThrows(BusinessException.class,()->service.update(new CityPreferenceUpdateDTO("330100"))).status());
        doThrow(remote404("CITY_NOT_FOUND")).when(cities).read(anyString(),anyString(),anyString());
        var missing=assertThrows(BusinessException.class,()->service.update(new CityPreferenceUpdateDTO("330100"))); assertEquals(404,missing.status()); assertEquals("CITY_NOT_FOUND",missing.code());
        doThrow(remote404("NOT_FOUND")).when(cities).read(anyString(),anyString(),anyString());
        assertEquals(503,assertThrows(BusinessException.class,()->service.update(new CityPreferenceUpdateDTO("330100"))).status());
        verifyNoInteractions(current,transaction);
    }
    @Test void missingProfileIs404AndExistingUpdateOnlyTouchesCity() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
            new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(),"profile-test"),UserProfile.class);
        var transaction=new IdentityCityPreferenceTransaction(profiles);
        assertEquals("USER_PROFILE_NOT_FOUND",assertThrows(BusinessException.class,()->transaction.update(7L,"330100")).code());
        verify(profiles,never()).insert(any(UserProfile.class));
        when(profiles.selectById(7L)).thenReturn(new UserProfile().setUserId(7L).setGender("MALE")); transaction.update(7L,"330100");
        verify(profiles).update(isNull(),any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
    }
    private feign.FeignException remote404(String code) {
        return feign.FeignException.errorStatus("city",feign.Response.builder().status(404).reason("missing")
            .request(feign.Request.create(feign.Request.HttpMethod.GET,"http://merchant/city",Map.of(),null,java.nio.charset.StandardCharsets.UTF_8,null))
            .body("{\"code\":\""+code+"\"}",java.nio.charset.StandardCharsets.UTF_8).build());
    }
}
