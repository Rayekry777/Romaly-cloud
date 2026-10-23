package com.roamly.product;

import com.roamly.clients.ShopProductClient;
import com.roamly.clients.ProductMediaClient;
import com.roamly.clients.MerchantClient;
import com.roamly.clients.IdentityClient;
import com.roamly.clients.TradeProductOrderClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns voucher product facts, rules, review state and stock. */
@SpringBootApplication(scanBasePackages = {"com.roamly.product", "com.ray"})
@MapperScan("com.ray.mapper")
@EnableFeignClients(clients = {
        ShopProductClient.class, ProductMediaClient.class, MerchantClient.class, IdentityClient.class,
        TradeProductOrderClient.class})
public class ProductApplication {
    public static void main(String[] args) {
        SpringApplication.run(ProductApplication.class, args);
    }
}
