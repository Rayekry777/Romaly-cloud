package com.roamly.identity.service;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/** Verifies production closes every document entry point and does not issue mock SMS codes. */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="spring.profiles.active=prod")
class IdentityProductionRuntimeTest {
    @Value("${local.server.port}") int port;
    @Test void productionDoesNotExposeDocumentationOrMockSms() throws Exception {
        var client=HttpClient.newHttpClient();
        String base="http://127.0.0.1:"+port;
        for(String path:new String[]{"/doc.html","/v3/api-docs","/v3/api-docs/swagger-config","/swagger-ui.html"}) {
            var response=client.send(HttpRequest.newBuilder(URI.create(base+path)).build(),HttpResponse.BodyHandlers.discarding());
            assertEquals(404,response.statusCode(),path);
        }
        String phone="136"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        var response=client.send(HttpRequest.newBuilder(URI.create(base+"/v1/auth/sms-codes"))
                .header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"phone\":\""+phone+"\",\"scene\":\"REGISTRATION\"}"))
                .build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(503,response.statusCode());
        assertTrue(response.body().contains("SMS_SERVICE_UNAVAILABLE"));
    }
}
