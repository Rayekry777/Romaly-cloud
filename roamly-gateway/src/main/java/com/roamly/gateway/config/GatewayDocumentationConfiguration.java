package com.roamly.gateway.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exposes only the fixed development and test documentation catalogue. */
@Configuration
@ConditionalOnProperty(name = "ray.gateway.docs.enabled", havingValue = "true")
public class GatewayDocumentationConfiguration {
    static final List<String> SERVICES = List.of("identity", "merchant", "platform", "content",
            "product", "trade", "finance", "support", "discovery", "voice");

    /** Supplies Knife4j with fixed service documents instead of discovery-generated URLs. */
    @RestController
    static class SwaggerConfigController {
        @GetMapping("/v3/api-docs/swagger-config")
        Map<String, Object> swaggerConfig() {
            List<Map<String, String>> urls = SERVICES.stream()
                    .map(service -> Map.of("name", service,
                            "url", "/v3/api-docs/" + service))
                    .toList();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("configUrl", "/v3/api-docs/swagger-config");
            result.put("urls", urls);
            result.put("urls.primaryName", "identity");
            return result;
        }
    }
}
