package com.roamly.probe;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real HTTP smoke tests for the selected Boot 4 / Jackson 3 / docs / Sa-Token combination. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class CompatibilityRuntimeTest {
    @Value("${local.server.port}") int port;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void realDocumentationHasValidReferencesAndOnlyKnife4jUi() throws Exception {
        var response = get("/v3/api-docs"); assertEquals(200, response.statusCode());
        var document = json.readTree(response.body());
        assertEquals("opaque", document.at("/components/securitySchemes/BearerAuth/bearerFormat").asString());
        assertEquals("compatibilityValidate", document.at("/paths/~1compatibility~1validation/post/operationId").asString());
        validateRefs(document, document);
        var ui = get("/doc.html"); assertEquals(200, ui.statusCode()); assertTrue(ui.body().toLowerCase().contains("html"));
        assertEquals(200, get("/v3/api-docs/swagger-config").statusCode());
        assertEquals(404, get("/swagger-ui/index.html").statusCode());
        assertEquals(404, get("/swagger-ui.html").statusCode());
        assertEquals(200, get("/actuator/health").statusCode());
    }

    @Test void opaqueBearerWithoutSessionIsRejected() throws Exception {
        var response=get("/compatibility/private"); assertEquals(401,response.statusCode());
        assertEquals("UNAUTHORIZED",json.readTree(response.body()).path("code").asString());
        var invalid=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/compatibility/private"))
                .header("Authorization","Bearer invalid").GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(401,invalid.statusCode());
    }

    @Test void validationIsActuallyExecutedWithJackson3Records() throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/compatibility/validation"))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"\",\"quantity\":0}")).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(400,response.statusCode());
        assertEquals("VALIDATION_FAILED",json.readTree(response.body()).path("code").asString());
        assertEquals(2,json.readTree(response.body()).path("fieldErrors").size());
    }

    private void validateRefs(JsonNode root, JsonNode node) {
        if(node.isObject()) for(var entry:node.properties()) {
            if(entry.getKey().equals("$ref")) assertFalse(root.at(entry.getValue().asString().substring(1)).isMissingNode());
            else validateRefs(root,entry.getValue());
        }
        else if(node.isArray()) node.forEach(child->validateRefs(root,child));
    }
}
