package com.roamly.content.config;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ContentIdentifierConfigurationTest {
    @Test
    void providesPositiveDefaultIdentifierGenerator() {
        new ApplicationContextRunner().withUserConfiguration(ContentIdentifierConfiguration.class)
                .run(context -> {
                    IdentifierGenerator generator = context.getBean(IdentifierGenerator.class);
                    assertInstanceOf(DefaultIdentifierGenerator.class, generator);
                    assertTrue(generator.nextId(this).longValue() > 0);
                });
    }
}
