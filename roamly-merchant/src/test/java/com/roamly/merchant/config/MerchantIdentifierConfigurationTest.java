package com.roamly.merchant.config;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class MerchantIdentifierConfigurationTest {
    @Test
    void registersDefaultGeneratorWhenDeploymentDoesNotProvideOne() {
        try (var context = new AnnotationConfigApplicationContext(MerchantIdentifierConfiguration.class)) {
            IdentifierGenerator generator = context.getBean(IdentifierGenerator.class);
            assertInstanceOf(DefaultIdentifierGenerator.class, generator);
            assertTrue(generator.nextId(this).longValue() > 0);
        }
    }
}
