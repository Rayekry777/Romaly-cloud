package com.roamly.identity.client;

import com.roamly.identity.exception.BusinessException;
import com.roamly.api.content.UserProfileCounts;
import com.roamly.clients.content.ContentUserProfileClient;
import com.roamly.clients.merchant.MerchantProfileCityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 独立身份读取content与merchant，不携带公开请求的Token或事务上下文。 */
@Service
public class IdentityProfileDependencies {
    private static final Logger log=LoggerFactory.getLogger(IdentityProfileDependencies.class);
    private final ContentUserProfileClient content;
    private final MerchantProfileCityClient merchant;
    private final HttpServletRequest request;
    public IdentityProfileDependencies(ContentUserProfileClient content,MerchantProfileCityClient merchant,HttpServletRequest request) {
        this.content=content; this.merchant=merchant; this.request=request;
    }
    /** 只接受完整且属于目标用户的权威统计；缺字段不能降级为零。 */
    public UserProfileCounts counts(Long userId) {
        try {
            var result=content.read(userId.toString(),requestId(),trace());
            if (result==null || !userId.toString().equals(result.userId()) || result.followee()==null
                    || result.fans()==null || result.postCount()==null || result.followee()<0 || result.fans()<0 || result.postCount()<0)
                throw new IllegalStateException("Invalid profile counts");
            return result;
        } catch (RuntimeException failure) {
            log.warn("[公开资料] content权威统计失败，failureType={}",failure.getClass().getSimpleName());
            throw new BusinessException(503,"CONTENT_PROFILE_SERVICE_UNAVAILABLE","公开资料统计服务暂不可用");
        }
    }
    /** 只有精确CITY_NOT_FOUND保留404，其他依赖或响应失败均关闭写入。 */
    public void requireEnabledCity(String cityCode) {
        try {
            var result=merchant.read(cityCode,requestId(),trace());
            if (result==null || !cityCode.equals(result.code())) throw new IllegalStateException("Invalid city receipt");
        } catch (RuntimeException failure) {
            if (failure instanceof FeignException remote && remote.status()==404 && cityNotFound(remote))
                throw BusinessException.notFound("CITY_NOT_FOUND","城市不存在或已停用");
            log.warn("[城市偏好] merchant权威城市查询失败，failureType={}",failure.getClass().getSimpleName());
            throw new BusinessException(503,"MERCHANT_CITY_SERVICE_UNAVAILABLE","城市服务暂不可用");
        }
    }
    private boolean cityNotFound(FeignException exception) {
        try { return "CITY_NOT_FOUND".equals(JsonMapper.builder().build().readTree(exception.contentUTF8()).path("code").asString()); }
        catch (RuntimeException invalid) { return false; }
    }
    private String requestId() {
        String value=request.getHeader("X-Roamly-Request-Id");
        return value!=null && value.matches("[A-Za-z0-9._:-]{1,128}") ? value : UUID.randomUUID().toString();
    }
    private String trace() {
        String value=request.getHeader("traceparent");
        return value!=null && value.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")
                ? value : "00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
    }
}
