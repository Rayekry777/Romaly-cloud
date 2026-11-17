package com.roamly.product.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ProductMybatisConfigurationTest {
    @Test
    void registersOneMysqlPaginationInterceptor() {
        try (var context = new AnnotationConfigApplicationContext(ProductMybatisConfiguration.class)) {
            var interceptor = context.getBean(MybatisPlusInterceptor.class);
            assertEquals(1, interceptor.getInterceptors().size());
            assertInstanceOf(PaginationInnerInterceptor.class, interceptor.getInterceptors().getFirst());
        }
    }
}
