package com.roamly.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 支付渠道模式；本阶段保持单体的MOCK、WECHAT和DISABLED三种配置语义。 */
@Component
@ConfigurationProperties(prefix = "ray.payment")
public class TradePaymentProperties {
    private String mode = "MOCK";

    public String getMode() { return mode; }

    public void setMode(String mode) {
        this.mode = mode == null ? "DISABLED" : mode.trim().toUpperCase();
    }
}
