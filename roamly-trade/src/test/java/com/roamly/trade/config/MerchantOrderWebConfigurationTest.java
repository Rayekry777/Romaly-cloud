package com.roamly.trade.config;

import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

class MerchantOrderWebConfigurationTest {
    @Test void mvcBootstrapDoesNotInstantiateFeignDependentAuthority() {
        var created = new AtomicInteger();
        new ApplicationContextRunner().withUserConfiguration(MerchantOrderWebConfiguration.class)
                .withBean("tradeAuthorityGateway",TradeAuthorityGateway.class,() -> {
                    created.incrementAndGet(); return mock(TradeAuthorityGateway.class);
                },definition -> definition.setLazyInit(true))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    context.getBean(MerchantOrderWebConfiguration.class).addInterceptors(new InterceptorRegistry());
                    assertEquals(0,created.get(),"MVC setup must not initialize Feign clients");
                });
    }
}
