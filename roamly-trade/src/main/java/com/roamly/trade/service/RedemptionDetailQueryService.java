package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.security.RedemptionFinancialAuthority;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialReference;
import java.util.*;
import org.springframework.stereotype.Service;

/** 按已授权核销历史组装31字段，当前券与资金状态不覆盖历史金额/名称。 */
@Service
public class RedemptionDetailQueryService {
    private final RedemptionDetailQueryRepository repository;
    private final TradeAuthorityGateway merchants;
    private final TradeAdminAuthorityService admins;
    private final RedemptionFinancialAuthority finance;
    public RedemptionDetailQueryService(RedemptionDetailQueryRepository repository,TradeAuthorityGateway merchants,
            TradeAdminAuthorityService admins,RedemptionFinancialAuthority finance) {
        this.repository=repository; this.merchants=merchants; this.admins=admins; this.finance=finance;
    }
    /** 核销员可以读取本店记录，其他店记录与缺失记录统一404。 */
    public VoucherRedemptionVO merchant(Long id) {
        var authority=merchants.requireMerchantRedemptionReader();
        return detail(repository.find(id,Long.valueOf(authority.shopId())));
    }
    /** 管理端先实时要求TRADE_READ，再读取全域核销历史。 */
    public VoucherRedemptionVO admin(Long id) {
        admins.current(); return detail(repository.find(id,null));
    }
    private VoucherRedemptionVO detail(RedemptionDetailQueryRepository.RedemptionRow row) {
        if (row==null) throw BusinessException.notFound("REDEMPTION_NOT_FOUND","核销记录不存在");
        return views(List.of(row),null).getFirst();
    }
    /** 列表与详情使用相同组装规则；已有完整资金上下文可复用，关联只在本次请求缓存。 */
    public List<VoucherRedemptionVO> views(List<RedemptionDetailQueryRepository.RedemptionRow> rows,
            Map<String,RedemptionFinancialContext> contexts) {
        if (rows.isEmpty()) return List.of();
        var states=contexts==null ? finance.read(rows.stream().map(row -> new RedemptionFinancialReference(row.id(),row.voucherId())).toList()) : contexts;
        var vouchers=new HashMap<String,RedemptionDetailQueryRepository.VoucherRow>();
        var orders=new HashMap<String,RedemptionDetailQueryRepository.OrderRow>();
        return rows.stream().map(row -> {
            if (!vouchers.containsKey(row.voucherId())) vouchers.put(row.voucherId(),repository.voucher(row.voucherId()));
            var voucher=vouchers.get(row.voucherId());
            String orderId=row.orderId()==null && voucher!=null ? voucher.orderId() : row.orderId();
            if (!orders.containsKey(orderId)) orders.put(orderId,repository.order(orderId));
            var order=orders.get(orderId); var state=states.get(row.id());
            if (state==null) throw new BusinessException(503,"FINANCE_AUTHORITY_UNAVAILABLE","核销财务服务暂不可用");
            boolean refunded=state.latestRefunded(),active=state.latestRefundActive();
            boolean canReverse="SUCCEEDED".equals(row.status())&&!refunded&&!active&&!state.settled();
            boolean canAssist=!refunded&&!active&&voucher!=null&&!"REFUNDED".equals(voucher.status())&&!"REFUNDING".equals(voucher.status());
            return new VoucherRedemptionVO(row.id(),row.voucherId(),row.orderId(),row.productId(),row.shopId(),row.operatorId(),
                    refunded?"REFUNDED":row.status(),refunded?"核销已退款":"REVERSED".equals(row.status())?"核销已撤销":canReverse?"可撤销核销":"已核销",
                    row.useCount(),voucher==null?null:voucher.remaining()==null?1:voucher.remaining(),voucher==null?null:voucher.code(),
                    row.productTitle(),row.productCover(),row.shopName(),row.operatorName(),row.method(),row.merchantNote(),row.income(),
                    canReverse,canAssist,state.latestRefundId(),order==null?null:order.orderSource(),order==null?null:order.dealChannel(),
                    order==null?null:order.promoterRole(),order==null?null:order.promoterName(),order==null?null:order.contentAddress(),
                    order==null?null:order.orderTime(),order==null?null:order.paidTime(),row.redeemedTime(),row.reversedTime(),row.reversalReason());
        }).toList();
    }
}
