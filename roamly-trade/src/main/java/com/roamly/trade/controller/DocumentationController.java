package com.roamly.trade.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 向独立Knife4j界面提供标准文档发现配置。 */
@Hidden
@RestController
public class DocumentationController {
    /** 返回trade实际OpenAPI地址，不暴露额外UI。 */
    @GetMapping("/v3/api-docs/swagger-config")
    public Map<String,Object> configuration() {
        return Map.of("urls",List.of(Map.of("name","trade","url","/v3/api-docs")));
    }
}
