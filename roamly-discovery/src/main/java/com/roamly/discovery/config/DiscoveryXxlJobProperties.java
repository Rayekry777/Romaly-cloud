package com.roamly.discovery.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Binds the opt-in discovery executor to internal XXL-JOB settings. */
@Component
@ConfigurationProperties(prefix = "ray.job")
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class DiscoveryXxlJobProperties {
    private String adminAddresses;
    private String accessToken;
    private String appName = "roamly-discovery";
    private String address;
    private String ip;
    private int port = 9998;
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
    public void validate() {
        if (adminAddresses == null || adminAddresses.isBlank() || accessToken == null || accessToken.isBlank()
                || appName == null || appName.isBlank() || logPath == null || logPath.isBlank()
                || port < 1 || port > 65535 || logRetentionDays < 1) {
            throw new IllegalStateException("discovery XXL-JOB configuration is incomplete");
        }
    }
}
