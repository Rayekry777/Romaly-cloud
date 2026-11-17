package com.roamly.merchant.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Supplies the standard Knife4j discovery document. */
@Hidden
@RestController
public class DocumentationController {
    @GetMapping("/v3/api-docs/swagger-config")
    public Map<String, Object> configuration() {
        return Map.of("urls", List.of(Map.of("name", "merchant", "url", "/v3/api-docs")));
    }
}
