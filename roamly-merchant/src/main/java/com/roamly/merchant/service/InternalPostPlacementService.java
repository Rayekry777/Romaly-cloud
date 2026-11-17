package com.roamly.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.merchant.dto.LocationContextDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.merchant.CityContentSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 使用merchant权威城市、区县和门店事实解析动态发布位置。 */
@Service
public class InternalPostPlacementService {
    private static final String DEFAULT_CITY_CODE = "310100";
    private final ShopMapper shops;
    private final CityMapper cities;
    private final LocationService locations;

    public InternalPostPlacementService(ShopMapper shops, CityMapper cities, LocationService locations) {
        this.shops = shops;
        this.cities = cities;
        this.locations = locations;
    }

    /** 保持单体对普通动态和探店动态的地域解析及错误语义。 */
    public PostPlacementSnapshot resolve(boolean shopVisit, String userCityCode, String shopId,
            Double longitude, Double latitude, String locationLabel) {
        if (shopVisit) return shop(shopId);
        if (longitude != null && latitude != null) {
            var context = locations.resolve(new LocationContextDTO(longitude, latitude, null));
            return new PostPlacementSnapshot(null, context.cityCode(), context.districtCode(),
                    context.locationLabel());
        }
        String cityCode = StringUtils.hasText(userCityCode) ? userCityCode.trim() : DEFAULT_CITY_CODE;
        if (!enabled(cityCode) && !DEFAULT_CITY_CODE.equals(cityCode)) cityCode = DEFAULT_CITY_CODE;
        if (!enabled(cityCode)) {
            throw new BusinessException(500, "DEFAULT_CITY_MISSING", "默认城市未正确配置");
        }
        return new PostPlacementSnapshot(null, cityCode, null, locationLabel);
    }

    /** 返回启用城市的最小权威快照，未知或停用城市保持单体的404语义。 */
    public CityContentSnapshot requireEnabledCity(String cityCode) {
        if (!enabled(cityCode)) {
            throw BusinessException.notFound("CITY_NOT_FOUND", "城市不存在或已停用");
        }
        return new CityContentSnapshot(cityCode);
    }

    private PostPlacementSnapshot shop(String value) {
        Long shopId;
        try {
            shopId = Long.parseLong(value == null ? "" : value);
            if (shopId <= 0) throw new NumberFormatException("non-positive");
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "探店动态必须选择分区和商户");
        }
        Shop shop = shops.selectById(shopId);
        if (shop == null || !"ACTIVE".equals(shop.getStatus())) {
            throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在或已停用");
        }
        if (!StringUtils.hasText(shop.getCityCode()) || !enabled(shop.getCityCode())) {
            throw new BusinessException(500, "SHOP_CITY_INVALID", "商户城市未正确配置");
        }
        if (!StringUtils.hasText(shop.getDistrictCode())) {
            throw new BusinessException(500, "SHOP_DISTRICT_INVALID", "商户区县未正确配置");
        }
        return new PostPlacementSnapshot(shop.getId().toString(), shop.getCityCode(),
                shop.getDistrictCode(), shop.getAddress());
    }

    private boolean enabled(String cityCode) {
        return cities.selectCount(new QueryWrapper<City>()
                .eq("code", cityCode).eq("status", 1)) > 0;
    }
}
