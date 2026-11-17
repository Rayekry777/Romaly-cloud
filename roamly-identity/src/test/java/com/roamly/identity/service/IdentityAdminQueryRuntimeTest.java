package com.roamly.identity.service;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 使用真实MySQL、Redis及HTTP验证治理读取和账号权威状态，不修改已有账号。 */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityAdminQueryRuntimeTest {
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private static final String USERS = "/v1/admin/users";

    @Test void filteringPrecedesStablePaginationAndSensitiveFieldsNeverEscape() throws Exception {
        String prefix = "query-" + UUID.randomUUID().toString().substring(0, 8);
        String admin = seed(prefix + "-root", "PLATFORM_ADMIN", false);
        String token = login(admin);
        seed(prefix + "-finance", "FINANCE", false);
        String disabled = seed(prefix + "-disabled", "FINANCE", false);
        jdbc.update("UPDATE admin_user SET status='DISABLED' WHERE username=?", disabled);
        var first = call("GET", USERS+"?keyword="+prefix+"&size=1", null, token, 200).path("data");
        var second = call("GET", USERS+"?keyword="+prefix+"&size=1&page=2", null, token, 200).path("data");
        assertEquals(3, first.path("total").asLong());
        assertEquals(1, first.path("items").size());
        assertTrue(Long.parseLong(first.at("/items/0/id").asString()) < Long.parseLong(second.at("/items/0/id").asString()));
        var item = first.at("/items/0");
        assertTrue(item.path("id").isString());
        assertFalse(item.has("passwordHash")); assertFalse(item.has("createdBy"));
        assertEquals(item, call("GET", USERS+"/"+item.path("id").asString(), null, token, 200).path("data"));
        var filtered = call("GET", USERS+"?keyword="+prefix+"&role=FINANCE&status=DISABLED", null, token, 200).path("data");
        assertEquals(1, filtered.path("total").asLong());
        assertEquals(disabled, filtered.at("/items/0/username").asString());
        var beyond = call("GET", USERS+"?keyword="+prefix+"&page=2147483647&size=100", null, token, 200).path("data");
        assertEquals(3, beyond.path("total").asLong()); assertEquals(0, beyond.path("items").size());
        String injection = URLEncoder.encode("' OR 1=1 --", StandardCharsets.UTF_8);
        assertEquals(0, call("GET", USERS+"?keyword="+injection, null, token, 200).at("/data/total").asLong());
    }

    @Test void roleAndForcePasswordRulesPrecedeTargetLookup() throws Exception {
        for (String role : List.of("FINANCE", "MERCHANT_REVIEWER", "CUSTOMER_SERVICE")) {
            String token = login(seed("role-"+UUID.randomUUID().toString().substring(0, 8), role, false));
            assertCode("GET", USERS, null, token, 403, "ADMIN_FORBIDDEN");
            assertCode("GET", USERS+"/bad-id", null, token, 403, "ADMIN_FORBIDDEN");
        }
        String name = seed("forced-"+UUID.randomUUID().toString().substring(0, 8), "PLATFORM_ADMIN", true);
        String token = login(name);
        assertCode("GET", USERS, null, token, 403, "PASSWORD_CHANGE_REQUIRED");
        assertCode("GET", USERS+"/bad-id", null, token, 403, "PASSWORD_CHANGE_REQUIRED");
        assertTrue(call("GET", "/v1/admin/auth/me", null, token, 200).at("/data/forcePasswordChange").asBoolean());
        call("PUT", "/v1/admin/auth/password", Map.of("currentPassword", "Roamly123", "newPassword", "Changed123"), token, 204);
        assertCode("GET", USERS, null, token, 401, "UNAUTHORIZED");
        String renewed = call("POST", "/v1/admin/auth/login", Map.of("username", name, "password", "Changed123"), null, 200).at("/data/token").asString();
        call("GET", USERS, null, renewed, 200);
    }

    @Test void roleChangesAndDisablingAreCheckedOnEveryRequest() throws Exception {
        String name = seed("state-"+UUID.randomUUID().toString().substring(0, 8), "PLATFORM_ADMIN", false);
        String first = login(name), second = login(name);
        call("GET", USERS, null, first, 200);
        jdbc.update("UPDATE admin_user SET role='FINANCE' WHERE username=?", name);
        assertCode("GET", USERS, null, first, 403, "ADMIN_FORBIDDEN");
        assertCode("GET", USERS, null, second, 403, "ADMIN_FORBIDDEN");
        jdbc.update("UPDATE admin_user SET status='DISABLED' WHERE username=?", name);
        assertCode("GET", USERS, null, first, 401, "UNAUTHORIZED");
        assertCode("POST", "/v1/admin/auth/logout", null, second, 401, "UNAUTHORIZED");
    }

    @Test void validationAndNotFoundErrorsKeepOriginalContract() throws Exception {
        assertCode("GET", USERS, null, null, 401, "UNAUTHORIZED");
        String token = login(seed("valid-"+UUID.randomUUID().toString().substring(0, 8), "PLATFORM_ADMIN", false));
        for (String query : List.of("page=0", "size=0", "size=101"))
            assertCode("GET", USERS+"?"+query, null, token, 400, "VALIDATION_FAILED");
        for (String id : List.of("0", "-1", "bad", "9223372036854775808"))
            assertCode("GET", USERS+"/"+id, null, token, 400, "INVALID_ID");
        assertCode("GET", USERS+"/9223372036854770000", null, token, 404, "ADMIN_USER_NOT_FOUND");
    }

    private String seed(String username, String role, boolean forced) {
        jdbc.update("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(?,?,?,?,'ACTIVE',?,0)",
            username, "$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO", "治理查询验收", role, forced);
        return username;
    }

    private String login(String username) throws Exception {
        return call("POST", "/v1/admin/auth/login", Map.of("username", username, "password", "Roamly123"), null, 200).at("/data/token").asString();
    }

    private void assertCode(String method, String path, Object body, String token, int status, String code) throws Exception {
        assertEquals(code, call(method, path, body, token, status).path("code").asString());
    }

    private JsonNode call(String method, String path, Object body, String token, int status) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer "+token);
        var response = http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() :
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), method+" "+path);
        return response.body().isEmpty() ? json.nullNode() : json.readTree(response.body());
    }
}
