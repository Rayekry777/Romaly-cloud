package com.roamly.product.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 绑定product执行器的内网注册参数。 */
@Component
@ConfigurationProperties(prefix = "ray.job")
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class ProductXxlJobProperties {
    private String adminAddresses;
    private String accessToken;
    private String appName = "roamly-product";
    private String address;
    private String ip;
    private int port = 9993;
    private String logPath = "/tmp/xxl-job";
    private int logRetentionDays = 30;

    public String getAdminAddresses() { return adminAddresses; }
    public void setAdminAddresses(String value) { adminAddresses = value; }
    public String getAccessToken() { return accessToken; }
    public void setAccessToken(String value) { accessToken = value; }
    public String getAppName() { return appName; }
    public void setAppName(String value) { appName = value; }
    public String getAddress() { return address; }
    public void setAddress(String value) { address = value; }
    public String getIp() { return ip; }
    public void setIp(String value) { ip = value; }
    public int getPort() { return port; }
    public void setPort(int value) { port = value; }
    public String getLogPath() { return logPath; }
    public void setLogPath(String value) { logPath = value; }
    public int getLogRetentionDays() { return logRetentionDays; }
    public void setLogRetentionDays(int value) { logRetentionDays = value; }

    /** 在创建网络监听器前拒绝空凭据和无效端口。 */
    public void validate() {
        required(adminAddresses, "XXL-JOB调度中心地址未配置");
        required(accessToken, "XXL-JOB访问令牌未配置");
        required(appName, "XXL-JOB执行器名称未配置");
        required(logPath, "XXL-JOB日志目录未配置");
        if (port <= 0 || port > 65535) {
            throw new IllegalStateException("XXL-JOB执行器端口无效");
        }
        if (logRetentionDays < 1) {
            throw new IllegalStateException("XXL-JOB日志保留天数必须大于0");
        }
    }

    private static void required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(message);
        }
    }
}
