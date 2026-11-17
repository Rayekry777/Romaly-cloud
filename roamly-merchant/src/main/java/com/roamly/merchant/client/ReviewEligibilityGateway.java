package com.roamly.merchant.client;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.trade.ConsumptionEligibility;
import com.roamly.clients.trade.TradeEligibilityClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 只读取trade的权威核销资格，失败时不降级为已消费。 */
@Slf4j
@Service
public class ReviewEligibilityGateway {
    private final TradeEligibilityClient client;
    private final HttpServletRequest request;

    public ReviewEligibilityGateway(TradeEligibilityClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** 查询当前消费者对指定门店的最新真实核销资格，任何下游异常都失败关闭。 */
    public ConsumptionEligibility query(String userId, String shopId) {
        var context = AdminAuthorityService.context(request);
        try {
            ConsumptionEligibility result = client.query(
                    userId, shopId, context.requestId(), context.traceparent());
            if (result == null || (result.eligible() && (result.latestRedeemedVoucherId() == null
                    || !result.latestRedeemedVoucherId().matches("[1-9][0-9]*")))) {
                throw new IllegalStateException("Trade eligibility response invalid");
            }
            return result;
        } catch (FeignException exception) {
            log.warn("[商户点评资格] trade调用失败，status={}", exception.status());
            throw new BusinessException(503, "TRADE_SERVICE_UNAVAILABLE", "消费资格服务暂不可用");
        } catch (RuntimeException exception) {
            if (exception instanceof BusinessException business) throw business;
            log.warn("[商户点评资格] trade响应无效，type={}", exception.getClass().getSimpleName());
            throw new BusinessException(503, "TRADE_SERVICE_UNAVAILABLE", "消费资格服务暂不可用");
        }
    }
}
