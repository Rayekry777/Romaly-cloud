package com.roamly.identity;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Owns consumers, their profiles and administrators; no foreign mappers are scanned. */
@SpringBootApplication(scanBasePackages={"com.roamly.identity", "com.ray"})
@MapperScan("com.ray.mapper")
public class IdentityApplication {
    public static void main(String[] args) { SpringApplication.run(IdentityApplication.class,args); }
}
