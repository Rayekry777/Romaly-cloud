package com.roamly.product;

import com.roamly.clients.merchant.ShopProductClient;
import com.roamly.clients.platform.ProductMediaClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.trade.TradeProductOrderClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns voucher product facts, rules, review state and stock. */
@SpringBootApplication(scanBasePackages = "com.roamly.product")
@MapperScan("com.roamly.product.mapper")
@EnableFeignClients(clients = {
        ShopProductClient.class, ProductMediaClient.class, MerchantClient.class, IdentityClient.class,
        TradeProductOrderClient.class})
public class ProductApplication {
    public static void main(String[] args) {
        SpringApplication.run(ProductApplication.class, args);
    }
}
