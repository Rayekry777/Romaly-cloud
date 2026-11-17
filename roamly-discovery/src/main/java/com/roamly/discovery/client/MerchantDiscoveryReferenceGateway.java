package com.roamly.discovery.client;

import com.roamly.discovery.exception.DiscoveryBusinessException;

import com.roamly.api.merchant.DiscoveryCityReference;
import com.roamly.api.merchant.DiscoveryLocationReference;
import com.roamly.api.merchant.DiscoveryShopTypeReference;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Converts merchant reference responses into validated discovery authority facts. */
@Component
public class MerchantDiscoveryReferenceGateway {
    private final MerchantDiscoveryReferenceClient client;
    private final HttpServletRequest request;

    public MerchantDiscoveryReferenceGateway(MerchantDiscoveryReferenceClient client,
            HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    public DiscoveryCategory validateCategory(long categoryId, Long typeId) {
        List<DiscoveryShopTypeReference> roots = clientCall(
                () -> client.shopTypes(requestId(), traceparent()));
        if (roots == null) {
            throw DiscoveryBusinessException.unavailable();
        }
        DiscoveryShopTypeReference root = roots.stream()
                .filter(item -> Long.toString(categoryId).equals(item.id()))
                .findFirst().orElse(null);
        if (root == null || (categoryId != 1L && categoryId != 2L)) {
            throw DiscoveryBusinessException.badRequest("INVALID_CATEGORY", "请选择美食或休闲娱乐");
        }
        if (root.name() == null || root.children() == null) {
            throw DiscoveryBusinessException.unavailable();
        }
        String typeName = null;
        if (typeId != null) {
            DiscoveryShopTypeReference child = root.children().stream()
                    .filter(item -> item != null && Long.toString(typeId).equals(item.id())
                            && root.id().equals(item.parentId()))
                    .findFirst().orElse(null);
            if (child == null) {
                throw DiscoveryBusinessException.badRequest("INVALID_CATEGORY", "二级分类不属于当前分区");
            }
            typeName = child.name();
        }
        return new DiscoveryCategory(root.name(), typeName);
    }

    public void requireEnabledCity(String cityCode) {
        List<DiscoveryCityReference> cities = clientCall(() -> client.cities(requestId(), traceparent()));
        if (cities == null) {
            throw DiscoveryBusinessException.unavailable();
        }
        boolean exists = cities.stream().filter(Objects::nonNull)
                .anyMatch(city -> cityCode.equals(city.code()));
        if (!exists) {
            throw DiscoveryBusinessException.notFound("CITY_NOT_FOUND", "城市尚未开放");
        }
    }

    public DiscoveryLocationReference resolve(double longitude, double latitude) {
        DiscoveryLocationReference context = clientCall(
                () -> client.resolve(longitude, latitude, requestId(), traceparent()));
        if (context == null) {
            throw DiscoveryBusinessException.unavailable();
        }
        if (context.cityCode() == null || context.cityCode().isBlank()) {
            throw DiscoveryBusinessException.unavailable();
        }
        return context;
    }

    private static <T> T clientCall(MerchantCall<T> call) {
        try {
            return call.invoke();
        } catch (FeignException exception) {
            throw DiscoveryBusinessException.unavailable();
        } catch (DiscoveryBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw DiscoveryBusinessException.unavailable();
        }
    }

    private String requestId() {
        String value = request.getHeader("X-Roamly-Request-Id");
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}")
                ? value : UUID.randomUUID().toString();
    }

    private String traceparent() {
        String value = request.getHeader("traceparent");
        return value != null && value.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")
                ? value : "00-" + UUID.randomUUID().toString().replace("-", "")
                        + "-1234567890123456-01";
    }

    @FunctionalInterface
    private interface MerchantCall<T> {
        T invoke();
    }

    public record DiscoveryCategory(String categoryName, String requestedTypeName) {}
}
