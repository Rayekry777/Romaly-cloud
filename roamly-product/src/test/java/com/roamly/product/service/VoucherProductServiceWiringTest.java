package com.roamly.product.service;

import com.roamly.product.service.impl.VoucherProductServiceImpl;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.product.client.ProductShopGateway;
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
