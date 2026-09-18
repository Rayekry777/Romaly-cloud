package com.roamly.probe;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Supplies Knife4j group discovery independently of Swagger UI auto-configuration. */
@RestController
@Hidden
public class DocumentationConfigurationController {
    @GetMapping("/v3/api-docs/swagger-config")
    public Map<String, Object> configuration() {
        return Map.of("urls", List.of(Map.of("name", "Roamly compatibility", "url", "/v3/api-docs")),
                "validatorUrl", "");
    }
}
