package com.roamly.identity.client;

import com.roamly.identity.config.SubscriptionSigning;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

public final class SubscriptionFacts {
    private SubscriptionFacts() {}
    public interface Source {
        @GetMapping("/internal/v1/subscriptions/{topic}/{user}/{since}")
        Map<String,String> lookup(@PathVariable("topic") String topic,
                @PathVariable("user") long user, @PathVariable("since") long since);
    }

    @FeignClient(name="roamly-trade",contextId="factstrade", configuration=SubscriptionSigning.class)
    public interface Trade extends Source {}

    @FeignClient(name="roamly-finance",contextId="factsfinance", configuration=SubscriptionSigning.class)
    public interface Finance extends Source {}

    @FeignClient(name="roamly-support",contextId="factssupport", configuration=SubscriptionSigning.class)
    public interface Support extends Source {}
}
