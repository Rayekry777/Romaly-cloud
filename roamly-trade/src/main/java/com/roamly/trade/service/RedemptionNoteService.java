package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.RedemptionNoteTransaction;

import com.roamly.trade.dto.RedemptionNoteUpdateDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherRedemptionVO;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 先完成权威详情组装，再短事务更新备注，保持失败响应时原备注不变。 */
@Service
@Slf4j
public class RedemptionNoteService {
    private final TradeAuthorityGateway authorities;
    private final RedemptionDetailQueryRepository snapshots;
    private final RedemptionDetailQueryService details;
    private final RedemptionNoteTransaction transaction;

    public RedemptionNoteService(TradeAuthorityGateway authorities, RedemptionDetailQueryRepository snapshots,
            RedemptionDetailQueryService details, RedemptionNoteTransaction transaction) {
        this.authorities = authorities; this.snapshots = snapshots; this.details = details; this.transaction = transaction;
    }

    /** 本店核销员可更新任意核销状态的备注，null/空白清空，其余使用原trim语义。 */
    public VoucherRedemptionVO update(Long id, RedemptionNoteUpdateDTO request) {
        var actor = authorities.requireMerchantRedemptionReader();
        long shopId = Long.parseLong(actor.shopId());
        var row = snapshots.find(id, shopId);
        if (row == null) throw BusinessException.notFound("REDEMPTION_NOT_FOUND", "核销记录不存在");
        String note = request.note() == null || request.note().isBlank() ? null : request.note().trim();
        String traceId = authorities.requestId();
        var updated = new RedemptionDetailQueryRepository.RedemptionRow(row.id(), row.voucherId(), row.orderId(),
                row.productId(), row.shopId(), row.operatorId(), row.status(), row.useCount(), row.productTitle(),
                row.productCover(), row.shopName(), row.operatorName(), row.method(), note, row.income(),
                row.redeemedTime(), row.reversedTime(), row.reversalReason());
        try {
            // 单体toVO在更新事务内，组装失败会回滚；提前完成组装避免提交后才返回资金503。
            var result = details.views(List.of(updated), null).getFirst();
            transaction.update(id, shopId, actor.id(), note, traceId);
            return result;
        } catch (RuntimeException exception) {
            try { transaction.failed(id, actor.id(), traceId); }
            catch (RuntimeException auditFailure) {
                log.error("[核销备注] 失败审计暂不可保存，redemptionId={}，failureType={}", id, auditFailure.getClass().getSimpleName());
            }
            throw exception;
        }
    }
}
