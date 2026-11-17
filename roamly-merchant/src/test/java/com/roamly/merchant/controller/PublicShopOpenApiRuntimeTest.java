package com.roamly.merchant.controller;

import com.roamly.merchant.config.MerchantWebConfiguration;
import com.roamly.merchant.security.AdminAuthorityService;
import com.roamly.merchant.service.PublicShopService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.exception.GlobalExceptionHandler;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.LocationService;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.vo.ShopVO;
import java.net.URI;
import java.net.http.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 实际Web运行时核对公开安全、参数约束与OpenAPI，不依赖数据库和外部服务。 */
@SpringBootTest(classes = PublicShopOpenApiRuntimeTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=public-shop-contract-test", "spring.cloud.nacos.discovery.enabled=false",
            "springdoc.swagger-ui.enabled=false", "sa-token.is-print=false"})
class PublicShopOpenApiRuntimeTest {
    @Configuration @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({ShopController.class, MerchantWebConfiguration.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean MerchantAuthService merchantAuthService() { return mock(MerchantAuthService.class); }
        @Bean AdminAuthorityService adminAuthorityService() { return mock(AdminAuthorityService.class); }
        @Bean LocationService locationService() { return mock(LocationService.class); }
        @Bean PublicShopService shops() {
            var service = mock(PublicShopService.class);
            when(service.list("330100", null, null, "POPULAR", 1, 10, null, null, null)).thenReturn(new PageResult<>(List.of(), 1, 10, 0));
            when(service.get(9L, null, null)).thenReturn(new ShopVO("9", "门店", "2", "a,b", "商圈", "地址", 120D, 30D,
                    88L, 3, 4, 49, "9-21", null));
            return service;
        }
    }
    @Value("${local.server.port}") int port;
    private HttpResponse<String> get(String path, boolean bearer) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (bearer) request.header("Authorization", "Bearer invalid-public-token");
        return HttpClient.newHttpClient().send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void actualOpenApiHasPublicRoutes14FieldsStringIdsAndValidationBounds() throws Exception {
        var response = get("/v3/api-docs", false); assertEquals(200, response.statusCode());
        var doc = JsonMapper.builder().build().readTree(response.body());
        var list = doc.at("/paths/~1v1~1shops/get"); var detail = doc.at("/paths/~1v1~1shops~1{shopId}/get");
        assertEquals("ShopController_list", list.path("operationId").asString());
        assertEquals("ShopController_get", detail.path("operationId").asString());
        assertTrue(list.path("security").isEmpty()); assertTrue(detail.path("security").isEmpty());
        assertTrue(list.path("responses").has("503")); assertTrue(detail.path("responses").has("404"));
        var shop = doc.at("/components/schemas/ShopVO/properties");
        assertEquals(14, shop.size()); assertEquals("string", shop.path("id").path("type").asString());
        assertEquals("string", shop.path("typeId").path("type").asString());
        var parameters = list.path("parameters");
        var city = java.util.stream.StreamSupport.stream(parameters.spliterator(), false).filter(value -> "cityCode".equals(value.path("name").asString())).findFirst().orElseThrow();
        assertTrue(city.path("required").asBoolean()); assertEquals("^[A-Za-z0-9_-]{1,16}$", city.path("schema").path("pattern").asString());
        assertEquals(200, get("/doc.html", false).statusCode()); assertEquals(404, get("/swagger-ui.html", false).statusCode());
    }

    @Test void publicEndpointsAcceptAnonymousOrInvalidBearerAndEnforceBounds() throws Exception {
        assertEquals(200, get("/v1/shops?cityCode=330100", false).statusCode());
        assertEquals(200, get("/v1/shops/9", true).statusCode());
        for (String query : List.of("cityCode=330100&page=0", "cityCode=330100&size=101", "cityCode=330100&size=0", "cityCode=bad!", "cityCode=330100&sort=popular")) {
            assertEquals(400, get("/v1/shops?" + query, false).statusCode());
        }
    }
}
