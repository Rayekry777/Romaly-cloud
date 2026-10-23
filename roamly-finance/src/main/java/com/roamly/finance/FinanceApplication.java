package com.roamly.finance;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 拥有支付、退款、账本和结算事实的资金服务。 */
@SpringBootApplication
@MapperScan("com.roamly.finance")
public class FinanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinanceApplication.class, args);
    }
}
