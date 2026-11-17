package com.roamly.product.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** product数据库插件配置，保证页码查询由MySQL执行真实分页。 */
@Configuration(proxyBeanMethods = false)
public class ProductMybatisConfiguration {
    /** 注册MyBatis-Plus的MySQL分页拦截器。 */
    @Bean
    MybatisPlusInterceptor productMybatisPlusInterceptor() {
        var interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
