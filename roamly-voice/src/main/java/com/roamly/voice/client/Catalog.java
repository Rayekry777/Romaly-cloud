package com.roamly.voice.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 无需个人数据的公开只读契约，按目标服务发现路由。 */
public final class Catalog {
    private Catalog() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data<T>(T data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page<T>(List<T> items) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Shop(
            String id,
            String name,
            Integer score,
            Long avgPrice,
            Double distance,
            Double longitude,
            Double latitude,
            String openHours,
            String images) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Found(Shop shop, String typeName, String categoryName, List<Offer> vouchers) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Offer(String id, String title, Long payAmount) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Review(String id, int score, String content) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Post(String id, String title, String contentPreview) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Product(
            String id,
            String shopId,
            String title,
            Long payAmount,
            String validityText,
            String usageRules,
            Integer stock,
            String status,
            Boolean reservationRequired,
            List<Item> packageItems,
            DiningFact diningFact) {
        public Product(
                String id,
                String shopId,
                String title,
                Long payAmount,
                String validityText,
                String usageRules) {
            this(
                    id,
                    shopId,
                    title,
                    payAmount,
                    validityText,
                    usageRules,
                    null,
                    null,
                    null,
                    List.of(),
                    null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(String name, Integer quantity) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DiningFact(
            Integer minPeople,
            Integer maxPeople,
            String spiceLevel,
            String servingTemperature,
            String source) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Detail(Product product) {}

    @FeignClient(name = "roamly-discovery", contextId = "voiceDiscovery")
    public interface Search {
        @GetMapping("/v1/shops/discovery")
        Data<Page<Found>> find(
                @RequestParam("cityCode") String city,
                @RequestParam("categoryId") int category,
                @RequestParam("keyword") String keyword,
                @RequestParam("sort") String sort,
                @RequestParam("page") int page,
                @RequestParam("size") int size,
                @RequestParam("longitude") Double lon,
                @RequestParam("latitude") Double lat);
    }

    @FeignClient(name = "roamly-content", contextId = "voiceContent")
    public interface Posts {
        @GetMapping("/v1/shops/{id}/posts")
        Data<Page<Post>> get(
                @PathVariable("id") String shop,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String traceparent);
    }

    @FeignClient(name = "roamly-merchant", contextId = "voiceReviews")
    public interface Reviews {
        @GetMapping("/v1/shops/{id}")
        Data<Shop> shop(
                @PathVariable("id") String shop,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String traceparent);

        @GetMapping("/v1/shops/{id}/reviews")
        Data<Page<Review>> get(
                @PathVariable("id") String shop,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String traceparent);
    }

    @FeignClient(name = "roamly-product", contextId = "voiceProducts")
    public interface Products {
        @GetMapping("/v1/shops/{id}/voucher-products")
        Data<List<Product>> list(
                @PathVariable("id") String shop,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String traceparent);

        @GetMapping("/v1/voucher-products/{id}")
        Data<Detail> get(
                @PathVariable("id") String product,
                @RequestHeader("X-Roamly-Request-Id") String requestId,
                @RequestHeader("traceparent") String traceparent);
    }
}
