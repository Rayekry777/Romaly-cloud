package com.roamly.discovery.service;

import com.roamly.discovery.dto.DiscoveryVoucherRow;
import com.roamly.discovery.dto.DiscoveryShopRow;
import com.roamly.discovery.dto.DiscoveryProjectionPage;
import com.roamly.discovery.result.DiscoveryPage;

import com.roamly.discovery.client.MerchantDiscoveryReferenceGateway;
import com.roamly.discovery.dto.DiscoveryQuery;
import com.roamly.discovery.exception.DiscoveryBusinessException;
import com.roamly.discovery.repository.DiscoveryProjectionRepository;
import com.roamly.discovery.vo.ShopDiscoveryView;
import com.roamly.discovery.vo.ShopView;
import com.roamly.discovery.vo.ShopVoucherSummaryView;

import com.roamly.api.merchant.DiscoveryLocationReference;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Applies the monolith's validation, sorting and two-voucher selection rules. */
@Service
public class ShopDiscoveryService {
    private static final Set<String> SORTS = Set.of("RECOMMENDED", "DISTANCE", "SALES", "SCORE");
    private final MerchantDiscoveryReferenceGateway merchant;
    private final DiscoveryProjectionRepository repository;
    private final Clock clock;

    @Autowired
    public ShopDiscoveryService(MerchantDiscoveryReferenceGateway merchant,
            DiscoveryProjectionRepository repository) {
        this(merchant, repository, Clock.systemDefaultZone());
    }

    ShopDiscoveryService(MerchantDiscoveryReferenceGateway merchant,
            DiscoveryProjectionRepository repository, Clock clock) {
        this.merchant = merchant;
        this.repository = repository;
        this.clock = clock;
    }

    public DiscoveryPage<ShopDiscoveryView> discover(String cityCode, long categoryId, Long typeId,
            String keyword, String sort, int page, int size, Double longitude, Double latitude) {
        if (page < 1 || size < 1 || size > 100) {
            throw DiscoveryBusinessException.badRequest("VALIDATION_FAILED", "分页参数不合法");
        }
        if ((longitude == null) != (latitude == null)) {
            throw DiscoveryBusinessException.badRequest("INCOMPLETE_COORDINATES", "请同时提供经纬度");
        }
        if (longitude != null && (!Double.isFinite(longitude) || !Double.isFinite(latitude)
                || longitude < -180 || longitude > 180 || latitude < -90 || latitude > 90)) {
            throw DiscoveryBusinessException.badRequest("INVALID_COORDINATES", "经纬度超出有效范围");
        }
        if (!SORTS.contains(sort)) {
            throw DiscoveryBusinessException.badRequest("INVALID_SHOP_SORT", "店铺排序方式无效");
        }
        if ("DISTANCE".equals(sort) && longitude == null) {
            throw DiscoveryBusinessException.badRequest("DISTANCE_REQUIRES_COORDINATES", "请恢复定位后使用距离排序");
        }
        merchant.validateCategory(categoryId, typeId);
        String effectiveCity = cityCode;
        String districtCode = null;
        if (longitude != null) {
            DiscoveryLocationReference context = merchant.resolve(longitude, latitude);
            effectiveCity = context.cityCode();
            districtCode = context.districtCode();
        }
        merchant.requireEnabledCity(effectiveCity);
        String term = keyword == null || keyword.isBlank() ? null : keyword.trim();
        DiscoveryQuery query = new DiscoveryQuery(effectiveCity, categoryId, typeId, term, sort,
                longitude, latitude, districtCode, Math.multiplyExact(page - 1, size), size,
                LocalDateTime.now(clock));
        DiscoveryProjectionPage projection = repository.load(query);
        List<ShopDiscoveryView> items = projection.shops().stream()
                .map(shop -> view(shop, projection.vouchersByShop())).toList();
        return new DiscoveryPage<>(items, page, size, projection.total());
    }

    private static ShopDiscoveryView view(DiscoveryShopRow shop,
            Map<Long, List<DiscoveryVoucherRow>> vouchersByShop) {
        List<DiscoveryVoucherRow> candidates = vouchersByShop.getOrDefault(shop.id(), List.of());
        List<ShopVoucherSummaryView> vouchers = selectVouchers(candidates).stream()
                .map(voucher -> new ShopVoucherSummaryView(Long.toString(voucher.id()), voucher.title(),
                        voucher.productType(), voucher.priceAmount(), voucher.marketAmount(),
                        voucher.totalUseCount(), voucher.soldCount()))
                .toList();
        ShopView shopView = new ShopView(Long.toString(shop.id()), shop.name(), Long.toString(shop.typeId()),
                shop.images(), shop.area(), shop.address(), shop.longitude(), shop.latitude(), shop.avgPrice(),
                shop.sold(), shop.comments(), shop.score(), shop.openHours(), shop.distance());
        long available = candidates.isEmpty() ? 0L : candidates.getFirst().availableCount();
        return new ShopDiscoveryView(shopView, Long.toString(shop.categoryId()), shop.categoryName(),
                shop.typeName(), shop.totalSold(), available, vouchers);
    }

    /** Search matches win both comparisons; selected product IDs are always distinct. */
    static List<DiscoveryVoucherRow> selectVouchers(List<DiscoveryVoucherRow> candidates) {
        if (candidates.stream().anyMatch(voucher -> voucher.priceAmount() == null
                || voucher.soldCount() == null)) {
            throw new IllegalStateException("saleable discovery voucher lacks required ranking fields");
        }
        Comparator<DiscoveryVoucherRow> match = Comparator.comparing(voucher -> !voucher.keywordMatched());
        Comparator<DiscoveryVoucherRow> hot = match
                .thenComparing(DiscoveryVoucherRow::soldCount, Comparator.reverseOrder())
                .thenComparing(DiscoveryVoucherRow::priceAmount)
                .thenComparing(DiscoveryVoucherRow::id);
        Comparator<DiscoveryVoucherRow> cheap = match
                .thenComparing(DiscoveryVoucherRow::priceAmount)
                .thenComparing(DiscoveryVoucherRow::soldCount, Comparator.reverseOrder())
                .thenComparing(DiscoveryVoucherRow::id);
        var first = candidates.stream().min(hot);
        if (first.isEmpty()) {
            return List.of();
        }
        List<DiscoveryVoucherRow> result = new ArrayList<>();
        result.add(first.get());
        candidates.stream().filter(voucher -> voucher.id() != first.get().id())
                .min(cheap).ifPresent(result::add);
        return List.copyOf(result);
    }
}
