package com.roamly.identity.controller;

import com.roamly.identity.config.IdentityWebConfiguration;
import com.roamly.identity.service.IdentityAvatarService;
import com.roamly.identity.service.IdentityCityPreferenceService;
import com.roamly.identity.service.IdentityPublicProfileQueryService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.GlobalExceptionHandler;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.service.UserAccountSecurityService;
import com.roamly.identity.service.UserProfileService;
import com.roamly.identity.service.UserService;
import com.roamly.identity.vo.PublicUserProfileVO;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes=IdentityProfileOpenApiRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.config.name=profile-alignment-test","spring.cloud.nacos.discovery.enabled=false","springdoc.swagger-ui.enabled=false","sa-token.is-print=false"})
class IdentityProfileOpenApiRuntimeTest {
    @Configuration @EnableAutoConfiguration(exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({UserController.class,IdentityWebConfiguration.class,GlobalExceptionHandler.class})
    static class Config {
        @Bean UserAccountSecurityService security() { return mock(UserAccountSecurityService.class); }
        @Bean UserService users() { return mock(UserService.class); }
        @Bean UserProfileService profiles() { return mock(UserProfileService.class); }
        @Bean AdminAuthService admins() { return mock(AdminAuthService.class); }
        @Bean IdentityCityPreferenceService cities() { return mock(IdentityCityPreferenceService.class); }
        @Bean IdentityAvatarService avatars() { return mock(IdentityAvatarService.class); }
        @Bean IdentityPublicProfileQueryService publicProfiles() {
            var mock=mock(IdentityPublicProfileQueryService.class);
            when(mock.read(9L)).thenReturn(new PublicUserProfileVO("9","公开名字","/media/a",UserGender.UNDISCLOSED,1,2,3)); return mock;
        }
    }
    @Value("${local.server.port}") int port;
    final HttpClient http=HttpClient.newHttpClient();
    HttpResponse<String> call(String method,String path,String body,String authorization) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");
        if(authorization!=null)request.header("Authorization",authorization);
        return http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void actualOpenApiHasSevenPublicFieldsStableOperationsAnd204City() throws Exception {
        var response=call("GET","/v3/api-docs",null,null);assertEquals(200,response.statusCode());
        var doc=JsonMapper.builder().build().readTree(response.body());
        var profile=doc.at("/paths/~1v1~1users~1{userId}~1profile/get");
        assertEquals("UserController_profile",profile.path("operationId").asString());assertTrue(profile.path("security").isEmpty());
        assertTrue(profile.path("responses").has("503")); assertEquals(7,doc.at("/components/schemas/PublicUserProfileVO/properties").size());
        var city=doc.at("/paths/~1v1~1users~1me~1city-preference/put");
        assertEquals("UserController_updateCityPreference",city.path("operationId").asString()); assertTrue(city.path("responses").has("204")); assertFalse(city.path("responses").has("200"));
        assertTrue(city.path("responses").has("401"));
        assertEquals("^[A-Za-z0-9_-]{1,16}$",doc.at("/components/schemas/CityPreferenceUpdateDTO/properties/cityCode/pattern").asString());
        var avatar=doc.at("/paths/~1v1~1users~1me~1avatar/put");
        assertEquals("UserController_updateAvatar",avatar.path("operationId").asString());assertTrue(avatar.path("responses").has("503"));
        assertEquals("#/components/schemas/CurrentUserProfileVO",avatar.at("/responses/200/content/application~1json/schema/properties/data/$ref").asString());
        assertEquals("^[1-9]\\d*$",doc.at("/components/schemas/AvatarUpdateDTO/properties/mediaId/pattern").asString());
        assertEquals(200,call("GET","/doc.html",null,null).statusCode());assertEquals(404,call("GET","/swagger-ui.html",null,null).statusCode());
    }
    @Test void actualConsumerInterceptorPrecedesMalformedCityBodyAndPublicProfileIgnoresInvalidBearer() throws Exception {
        var rejected=call("PUT","/v1/users/me/city-preference","{bad",null); assertEquals(401,rejected.statusCode());
        assertEquals("UNAUTHORIZED",JsonMapper.builder().build().readTree(rejected.body()).path("code").asString());
        assertEquals(401,call("PUT","/v1/users/me/avatar","{bad",null).statusCode());
        assertEquals(200,call("GET","/v1/users/9/profile",null,null).statusCode());
        assertEquals(200,call("GET","/v1/users/9/profile",null,"Bearer invalid-public-token").statusCode());
        assertEquals(400,call("GET","/v1/users/not-a-long/profile",null,null).statusCode());
    }
}
