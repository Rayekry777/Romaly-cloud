package com.roamly.support.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 为Knife4j返回support服务的标准OpenAPI发现配置。 */
@Hidden
@RestController
public class SupportDocumentationController {
    /** 返回support实际OpenAPI地址，不额外开放Swagger UI。 */
    @GetMapping("/v3/api-docs/swagger-config")
    public Map<String, Object> configuration() {
        return Map.of("urls", List.of(Map.of("name", "support", "url", "/v3/api-docs")));
    }
}
