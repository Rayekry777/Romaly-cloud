package com.roamly.finance.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 为Knife4j返回finance的标准OpenAPI发现配置。 */
@Hidden
@RestController
public class FinanceDocumentationController {
    /** 返回finance实际OpenAPI地址，不额外开放Swagger UI。 */
    @GetMapping("/v3/api-docs/swagger-config")
    public Map<String, Object> configuration() {
        return Map.of("urls", List.of(Map.of("name", "finance", "url", "/v3/api-docs")));
    }
}
