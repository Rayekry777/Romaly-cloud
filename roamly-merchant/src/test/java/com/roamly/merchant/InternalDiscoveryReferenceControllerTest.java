package com.roamly.merchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.service.CityService;
import com.ray.service.LocationService;
import com.ray.service.ShopTypeService;
import com.ray.vo.CityVO;
import com.ray.vo.LocationContextVO;
import com.ray.vo.ShopTypeTreeVO;
import com.roamly.api.merchant.DiscoveryCityReference;
import com.roamly.api.merchant.DiscoveryLocationReference;
import com.roamly.api.merchant.DiscoveryShopTypeReference;
import java.util.List;
import org.junit.jupiter.api.Test;

class InternalDiscoveryReferenceControllerTest {
    private final CityService cities = mock(CityService.class);
    private final ShopTypeService types = mock(ShopTypeService.class);
    private final LocationService locations = mock(LocationService.class);
    private final InternalDiscoveryReferenceController controller =
            new InternalDiscoveryReferenceController(cities, types, locations);

    @Test
    void returnsOnlyExistingAuthorityViewModels() {
        var city = new CityVO("330100", "杭州");
        var type = new ShopTypeTreeVO("1", "美食", null, List.of());
        var location = new LocationContextVO("330100", "杭州", "330106", "西湖", null,
                null, 120.1D, 30.2D, null, "RESOLVED");
        when(cities.listEnabled()).thenReturn(List.of(city));
        when(types.tree()).thenReturn(List.of(type));
        when(locations.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(location);

        assertEquals(List.of(new DiscoveryCityReference("330100")), controller.cities());
        assertEquals(List.of(new DiscoveryShopTypeReference("1", "美食", null, List.of())),
                controller.shopTypes());
        assertEquals(new DiscoveryLocationReference("330100", "330106"),
                controller.locationContext(120.1D, 30.2D));
        verify(locations).resolve(new com.ray.dto.LocationContextDTO(120.1D, 30.2D, null));
    }
}
