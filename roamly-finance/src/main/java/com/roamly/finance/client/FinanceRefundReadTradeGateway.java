package com.roamly.finance.client;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;

import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.RefundOrderReference;
import com.roamly.clients.trade.TradeRefundReadClient;
import feign.FeignException;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 以独立只读服务身份获取trade退款候选与订单引用。 */
@Service
public class FinanceRefundReadTradeGateway {
    private static final Logger log = LoggerFactory.getLogger(FinanceRefundReadTradeGateway.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TradeRefundReadClient trade;
    private final FinanceMerchantAfterSalesAuthority authority;

    public FinanceRefundReadTradeGateway(TradeRefundReadClient trade,
            FinanceMerchantAfterSalesAuthority authority) {
        this.trade = trade;
        this.authority = authority;
    }

    /** 定位本店退款候选，trade明确未找到时保留404。 */
    public MerchantRefundCandidateSnapshot candidate(long shopId, long orderId, String codeHash) {
        try {
            MerchantRefundCandidateSnapshot response = trade.candidate(
                    Long.toString(shopId), Long.toString(orderId), codeHash,
                    authority.requestId(), authority.traceparent());
            validateCandidate(response);
            return response;
        } catch (FeignException exception) {
            if (exception.status() == 404 && "REFUND_CANDIDATE_NOT_FOUND".equals(
                    downstreamCode(exception))) {
                throw FinanceBusinessException.notFound("REFUND_CANDIDATE_NOT_FOUND", "未找到本店订单或券码");
            }
            throw unavailable(exception);
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("[商户售后查询] trade退款候选回执无效");
            throw unavailable();
        }
    }

    /** 批量读取订单当前商品标题，严格拒绝越界或重复回执。 */
    public Map<Long, RefundOrderReference> orderReferences(List<Long> orderIds) {
        if (orderIds.isEmpty()) return Map.of();
        if (orderIds.size() > 100 || orderIds.stream().anyMatch(id -> id == null || id < 1)) {
            throw new IllegalArgumentException("Refund order reference batch out of bounds");
        }
        try {
            String joined = orderIds.stream().map(String::valueOf)
                    .collect(java.util.stream.Collectors.joining("-"));
            List<RefundOrderReference> response = trade.orderReferences(joined,
                    authority.requestId(), authority.traceparent());
            if (response == null || response.size() > orderIds.size()) throw new IllegalArgumentException();
            var expected = new java.util.HashSet<>(orderIds);
            var result = new LinkedHashMap<Long, RefundOrderReference>();
            for (RefundOrderReference item : response) {
                long id = parse(item == null ? null : item.orderId());
                parse(item.productId());
                if (!expected.contains(id) || result.putIfAbsent(id, item) != null) throw new IllegalArgumentException();
            }
            return Map.copyOf(result);
        } catch (FeignException exception) {
            throw unavailable(exception);
        } catch (RuntimeException exception) {
            log.warn("[商户售后查询] trade订单引用回执无效");
            throw unavailable();
        }
    }

    /** 解析本店完整券码HMAC，未命中返回null。 */
    public Long resolveVoucher(long shopId, String codeHash) {
        try {
            var response = trade.resolveVoucher(Long.toString(shopId), codeHash,
                    authority.requestId(), authority.traceparent());
            if (response == null) throw new IllegalArgumentException();
            return response.voucherId() == null ? null : parse(response.voucherId());
        } catch (FeignException exception) {
            throw unavailable(exception);
        } catch (RuntimeException exception) {
            log.warn("[商户售后查询] trade券码解析回执无效");
            throw unavailable();
        }
    }

    private long parse(String value) {
        long parsed = Long.parseLong(value);
        if (parsed < 1) throw new NumberFormatException();
        return parsed;
    }

    private void validateCandidate(MerchantRefundCandidateSnapshot response) {
        if (response == null || response.status() == null || response.status().isBlank()) {
            throw new IllegalArgumentException();
        }
        parse(response.orderId());
        var ids = new HashSet<Long>();
        for (MerchantRefundCandidateSnapshot.Voucher voucher : response.vouchers()) {
            if (voucher == null || voucher.status() == null || voucher.status().isBlank()) {
                throw new IllegalArgumentException();
            }
            if (voucher.productExists() == null
                    || Boolean.TRUE.equals(voucher.productExists())
                        && (voucher.refundAnytime() == null || voucher.refundExpired() == null)) {
                throw new IllegalArgumentException();
            }
            long voucherId = parse(voucher.voucherId());
            if (!ids.add(voucherId)) {
                throw new IllegalArgumentException();
            }
        }
        if (response.matchedVoucherId() != null
                && !ids.contains(parse(response.matchedVoucherId()))) {
            throw new IllegalArgumentException();
        }
    }
    private FinanceBusinessException unavailable(FeignException exception) {
        log.warn("[商户售后查询] trade调用失败，status={}", exception.status());
        return unavailable();
    }
    private String downstreamCode(FeignException exception) {
        try { return JSON.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }
    private FinanceBusinessException unavailable() {
        return new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE", "交易服务暂不可用");
    }
}
