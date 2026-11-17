package com.roamly.merchant.service;

import com.roamly.merchant.repository.PublicShopRepository;
import com.roamly.merchant.security.PublicShopProductAuthority;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.vo.ShopVO;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 保留单体公开门店筛选、城市隔离和两种距离算法。 */
@Service
public class PublicShopService {
    private final PublicShopRepository repository;
    private final PublicShopProductAuthority products;

    public PublicShopService(PublicShopRepository repository, PublicShopProductAuthority products) {
        this.repository = repository; this.products = products;
    }

    /** 公开详情不读取商品域，停用状态实时生效。 */
    public ShopVO get(Long id, Double longitude, Double latitude) {
        coordinates(longitude, latitude);
        ShopVO shop = repository.findActive(id);
        if (shop == null) throw new BusinessException(404, "SHOP_NOT_FOUND", "商户不存在或已停用");
        if (longitude == null) return shop;
        double distance = shop.longitude() == null || shop.latitude() == null ? 0D
                : haversine(longitude, latitude, shop.longitude(), shop.latitude());
        return new ShopVO(shop.id(), shop.name(), shop.typeId(), shop.images(), shop.area(), shop.address(),
                shop.longitude(), shop.latitude(), shop.avgPrice(), shop.sold(), shop.comments(), shop.score(), shop.openHours(), distance);
    }

    /** 商品适用筛选在总数与分页之前完成；空本域候选跳过跨服务读取。 */
    public PageResult<ShopVO> list(String cityCode, Long typeId, String keyword, String sort, int page, int size,
            Long productId, Double longitude, Double latitude) {
        String city = StringUtils.hasText(cityCode) ? cityCode.trim() : null;
        if (city == null || !repository.cityEnabled(city)) {
            throw new BusinessException(404, "CITY_NOT_FOUND", "城市不存在或暂未开放");
        }
        if (!StringUtils.hasText(sort)) throw new BusinessException(400, "INVALID_SHOP_SORT", "商户排序方式无效");
        String ordering = sort.trim().toUpperCase(Locale.ROOT);
        if (!List.of("POPULAR", "SCORE", "DISTANCE").contains(ordering)) {
            throw new BusinessException(400, "INVALID_SHOP_SORT", "商户排序方式仅支持 DISTANCE、SCORE、POPULAR");
        }
        coordinates(longitude, latitude);
        if ("DISTANCE".equals(ordering) && longitude == null) {
            throw new BusinessException(400, "DISTANCE_REQUIRES_COORDINATES", "DISTANCE 排序必须同时提供 longitude 和 latitude");
        }
        String search = StringUtils.hasText(keyword) ? keyword.trim() : null;
        var filter = new PublicShopRepository.Filter(city, typeId, search, null);
        long total = repository.count(filter);
        if (total == 0) return new PageResult<>(List.of(), page, size, 0);
        if (productId != null) {
            Long shopId = products.shopOf(productId);
            if (shopId == null) return new PageResult<>(List.of(), page, size, 0);
            filter = new PublicShopRepository.Filter(city, typeId, search, shopId);
            total = repository.count(filter);
            if (total == 0) return new PageResult<>(List.of(), page, size, 0);
        }
        long offset = ((long) page - 1) * size;
        var items = repository.page(filter, ordering, longitude, latitude, offset, size);
        return new PageResult<>(items, page, size, total);
    }

    private static void coordinates(Double longitude, Double latitude) {
        if ((longitude == null) != (latitude == null)) throw new BusinessException(400, "INCOMPLETE_COORDINATES", "longitude 和 latitude 必须同时提供");
        if (longitude != null && (longitude < -180 || longitude > 180 || latitude < -90 || latitude > 90)) {
            throw new BusinessException(400, "INVALID_COORDINATES", "经纬度超出有效范围");
        }
    }

    private static double haversine(double lon1, double lat1, double lon2, double lat2) {
        double lat = Math.toRadians(lat2 - lat1), lon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(lat / 2) * Math.sin(lat / 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.sin(lon / 2) * Math.sin(lon / 2);
        return 6_371_000D * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
