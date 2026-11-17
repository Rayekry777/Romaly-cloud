package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

import com.ray.mapper.VoucherPackageItemMapper;
import com.ray.mapper.VoucherProductCashRuleMapper;
import com.ray.mapper.VoucherProductDetailMapper;
import com.ray.mapper.VoucherProductDiscountRuleMapper;
import com.ray.mapper.VoucherProductMapper;
import com.ray.mapper.VoucherProductMultiUseRuleMapper;
import com.ray.mapper.VoucherProductTagMapper;
import com.roamly.product.ProductShopGateway;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

class VoucherProductServiceWiringTest {

    @Test
    void springSelectsTheRuntimeDependencyConstructor() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(VoucherProductMapper.class, () -> mock(VoucherProductMapper.class));
            context.registerBean(VoucherPackageItemMapper.class, () -> mock(VoucherPackageItemMapper.class));
            context.registerBean(VoucherProductDetailMapper.class, () -> mock(VoucherProductDetailMapper.class));
            context.registerBean(VoucherProductTagMapper.class, () -> mock(VoucherProductTagMapper.class));
            context.registerBean(VoucherProductCashRuleMapper.class, () -> mock(VoucherProductCashRuleMapper.class));
            context.registerBean(VoucherProductDiscountRuleMapper.class,
                    () -> mock(VoucherProductDiscountRuleMapper.class));
            context.registerBean(VoucherProductMultiUseRuleMapper.class,
                    () -> mock(VoucherProductMultiUseRuleMapper.class));
            context.registerBean(ProductShopGateway.class, () -> mock(ProductShopGateway.class));
            context.registerBean(JsonMapper.class, () -> JsonMapper.builder().findAndAddModules().build());
            context.register(VoucherProductServiceImpl.class);

            context.refresh();

            assertNotNull(context.getBean(VoucherProductServiceImpl.class));
        }
    }
}
