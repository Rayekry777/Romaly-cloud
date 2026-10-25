package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** trade成功预占退款券后的不可变回执，供finance创建退款主表和逐券明细。 */
@Schema(description = "退款券预占回执")
public record RefundReservationReceipt(
        String refundId,
        String orderId,
        String userId,
        String shopId,
        String productTitle,
        Long amount,
        String decisionStatus,
        List<RefundVoucherSnapshot> items) {
}
