package com.roamly.identity.client;

import com.roamly.identity.config.HistorySigning;
import com.roamly.identity.result.Result;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 仅使用公开目标摘要和独立授权的本人消费类别，不跨库访问。 */
public final class LearningCatalog {
    private LearningCatalog() {}

    public record Shop(String name, String typeId) {}

    public record Product(String shopId, String title) {}

    public record Detail(Product product) {}

    public record Use(String category, long at) {}

    @FeignClient(name = "roamly-merchant", contextId = "learningShops")
    public interface Shops {
        @GetMapping("/v1/shops/{id}")
        Result<Shop> get(
                @PathVariable("id") long id,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String trace);
    }

    @FeignClient(name = "roamly-product", contextId = "learningProducts")
    public interface Products {
        @GetMapping("/v1/voucher-products/{id}")
        Result<Detail> get(
                @PathVariable("id") long id,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String trace);
    }

    @FeignClient(
            name = "roamly-trade",
            contextId = "learningHistory",
            configuration = HistorySigning.class)
    public interface History {
        @GetMapping("/internal/v1/learning/users/{userId}/usage")
        List<Use> get(@PathVariable("userId") long userId);
    }
}
