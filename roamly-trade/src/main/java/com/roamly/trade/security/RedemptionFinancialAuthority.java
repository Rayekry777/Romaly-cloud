package com.roamly.trade.security;

import com.roamly.trade.client.TradeStockGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.clients.finance.FinanceRedemptionReadClient;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 只使用独立只读身份读取finance，任何不完整或越界回执均失败关闭。 */
@Service @Slf4j
public class RedemptionFinancialAuthority {
    private final FinanceRedemptionReadClient client;
    private final HttpServletRequest request;
    public RedemptionFinancialAuthority(FinanceRedemptionReadClient client,HttpServletRequest request) { this.client=client; this.request=request; }

    /** 校验整批输入及逐个回执身份，不把查询失败或缺行解释为未退款/未结算。 */
    public Map<String,RedemptionFinancialContext> read(List<RedemptionFinancialReference> references) {
        try {
            if (references==null || references.size()>100) throw new IllegalArgumentException("Invalid reference batch");
            if (references.isEmpty()) return Map.of();
            var expected = new HashMap<String,String>();
            for (var ref:references) {
                if (ref==null || !positive(ref.redemptionId()) || !positive(ref.voucherId())
                        || expected.putIfAbsent(ref.redemptionId(),ref.voucherId())!=null) throw new IllegalArgumentException("Invalid reference");
            }
            String id=request.getHeader("X-Roamly-Request-Id"),trace=request.getHeader("traceparent");
            if (id==null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id=UUID.randomUUID().toString();
            if (trace==null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) trace=TradeStockGateway.traceparent();
            var response=client.query(id,trace,new RedemptionFinancialContextQuery(references));
            if (response==null || response.size()!=expected.size()) throw new IllegalArgumentException("Incomplete context reply");
            var result=new HashMap<String,RedemptionFinancialContext>();
            for (var row:response) {
                if (row==null || !Objects.equals(expected.get(row.redemptionId()),row.voucherId()) || !expected.containsKey(row.redemptionId())
                        || row.latestRefundId()!=null && !positive(row.latestRefundId()) || row.latestRefunded()==null || row.latestRefundActive()==null
                        || row.anyRefundSucceeded()==null || row.settled()==null || result.putIfAbsent(row.redemptionId(),row)!=null)
                    throw new IllegalArgumentException("Invalid context reply");
            }
            return Map.copyOf(result);
        } catch (RuntimeException failure) {
            log.warn("[核销资金查询] 权威批查失败，failureType={}",failure.getClass().getSimpleName());
            throw new BusinessException(503,"FINANCE_AUTHORITY_UNAVAILABLE","核销财务服务暂不可用");
        }
    }
    private boolean positive(String value) {
        try { return value!=null && value.matches("[1-9][0-9]{0,18}") && Long.parseLong(value)>0; }
        catch (NumberFormatException ignored) { return false; }
    }
}
