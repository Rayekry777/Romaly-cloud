package com.roamly.trade;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 拥有订单、用户券与核销事实的交易服务。 */
@SpringBootApplication
@MapperScan("com.roamly.trade")
public class TradeApplication {
    public static void main(String[] args) { SpringApplication.run(TradeApplication.class,args); }
}
