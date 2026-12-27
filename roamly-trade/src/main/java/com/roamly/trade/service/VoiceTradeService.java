package com.roamly.trade.service;

import com.roamly.api.trade.VoiceTradeContract.*;
import com.roamly.trade.exception.BusinessException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

/** 仅向助手提供最小摘要与预览，确认入口单独认证。 */
@Service
@lombok.RequiredArgsConstructor
public class VoiceTradeService {
    private final JdbcTemplate db;
    private final AssistantLease lease;
    private final com.roamly.trade.security.TradeAuthorityGateway authority;
    private final VoucherOrderConfirmationService pricing;
    private final VoucherOrderService orders;
    private final ConsumerOrderCancelService cancel;

    @Value("${voice.actions.enabled:false}")
    private boolean enabled;

    public record Outcome(String actionId, String status, String orderId, String orderStatus) {}

    private record Action(
            String id,
            String session,
            long version,
            String epoch,
            String type,
            long target,
            long shop,
            String title,
            int qty,
            long amount,
            String status,
            String orderId,
            String expires) {}

    private long owner() {
        return Long.parseLong(authority.requireConsumer().id());
    }

    /** 所有读取都限定在当前消费者，撤回只作废尚未执行的卡。 */
    @Transactional
    public List<Card> handle(TradeRequest q) {
        long user = owner();
        if ("ORDERS".equals(q.op()) || "WALLET".equals(q.op())) return summaries(user, q);
        if (!enabled && !"DISMISS".equals(q.op())) throw disabled();
        if (q.sessionId() == null
                || !q.sessionId().matches("[0-9a-f-]{36}")
                || q.turnId() == null
                || !q.turnId().matches("[A-Za-z0-9_-]{1,64}"))
            throw BusinessException.badRequest("INVALID_ACTION", "无效的会话或轮次");
        if (!Set.of("BUY", "CANCEL", "DISMISS").contains(q.op()) || q.version() < 0)
            throw BusinessException.badRequest("INVALID_ACTION", "不支持该操作");
        boolean dismiss = "DISMISS".equals(q.op());
        String epoch = dismiss ? null : requireEpoch(user, q.sessionId(), q.version());
        var existing =
                db.query(
                        """
SELECT *,expires_at<=CURRENT_TIMESTAMP expired FROM voice_trade_action
WHERE user_id=? AND session_id=? ORDER BY context_version DESC LIMIT 1 FOR UPDATE
""",
                        (rs, n) ->
                                new Object[] {
                                    rs.getLong("context_version"), rs.getString("turn_id"), row(rs)
                                },
                        user,
                        q.sessionId());
        if (!existing.isEmpty()) {
            var prev = existing.getFirst();
            if (prev[1].equals(q.turnId()) && !"DISMISS".equals(q.op())) {
                Action same = (Action) prev[2];
                if (same.version() != q.version() || !epoch.equals(same.epoch())
                        || !same.type().equals(q.op())
                        || !Long.toString(same.target()).equals(q.targetId())
                        || "BUY".equals(q.op()) && same.qty() != q.quantity()) throw stale();
                return List.of(card(same));
            }
            if ((long) prev[0] >= q.version()) throw stale();
        }
        db.update(
                """
                UPDATE voice_trade_action SET status='SUPERSEDED'
                WHERE user_id=? AND session_id=? AND status='PENDING'
                """,
                user,
                q.sessionId());
        if ("DISMISS".equals(q.op())) return List.of();
        long target = parseId(q.targetId());
        String title;
        long shop, amount;
        int qty;
        if ("BUY".equals(q.op())) {
            if (q.quantity() < 1 || q.quantity() > 99)
                throw BusinessException.badRequest("INVALID_QUANTITY", "数量应在 1 到 99 之间");
            var quote = pricing.confirm(target, q.quantity());
            shop = Long.parseLong(quote.shopId());
            title = quote.productTitle();
            amount = quote.payAmount();
            qty = quote.quantity();
        } else {
            var orders =
                    db.query(
                            """
                            SELECT shop_id,product_title,pay_amount,quantity FROM voucher_order
                            WHERE id=? AND user_id=? AND status='PENDING_PAYMENT'
                            """,
                            (rs, n) ->
                                    new Object[] {
                                        rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getInt(4)
                                    },
                            target,
                            user);
            if (orders.isEmpty())
                throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "只能取消自己的待支付订单");
            var o = orders.getFirst();
            shop = (long) o[0];
            title = (String) o[1];
            amount = (long) o[2];
            qty = (int) o[3];
        }
        // 远端询价期间可能发生服务降级、会话退出或改量。
        if (!epoch.equals(requireEpoch(user, q.sessionId(), q.version()))) throw stale();
        String id = UUID.randomUUID().toString();
        try {
            db.update(
                    """
INSERT INTO voice_trade_action
(action_id,user_id,session_id,turn_id,context_version,assistant_epoch,action_type,target_id,shop_id,title,quantity,pay_amount,expires_at)
VALUES(?,?,?,?,?,?,?,?,?,?,?,?,TIMESTAMPADD(SECOND,120,CURRENT_TIMESTAMP))
""",
                    id, user, q.sessionId(), q.turnId(), q.version(), epoch, q.op(), target,
                    shop, title, qty, amount);
        } catch (org.springframework.jdbc.BadSqlGrammarException schema) {
            // 滚动部署期间旧表尚未增加可用版本列，只允许查询与撤回。
            String state = schema.getSQLException().getSQLState();
            if ("42S22".equals(state) || "42122".equals(state)) throw disabled();
            throw schema;
        }
        return List.of(card(load(user, id)));
    }

    private long parseId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // 与越界编号统一返回请求错误，不返回内部解析异常。
        }
        throw BusinessException.badRequest("INVALID_ACTION", "无效的目标编号");
    }

    private String requireEpoch(long user, String session, long version) {
        String epoch = lease.current(user, session, version);
        if (epoch == null) throw disabled();
        return epoch;
    }

    private List<Card> summaries(long user, TradeRequest q) {
        boolean wallet = "WALLET".equals(q.op());
        String sql =
                wallet
                        ? """
SELECT v.id,v.shop_id,o.product_title,
CASE WHEN v.status IN ('UNUSED','PARTIALLY_USED') AND v.expire_time<=NOW() THEN 'EXPIRED'
     WHEN v.status IN ('UNUSED','PARTIALLY_USED') AND v.valid_begin_time>NOW() THEN 'NOT_STARTED'
     ELSE v.status END AS status,v.expire_time,v.remaining_use_count FROM user_voucher v
JOIN voucher_order o ON o.id=v.order_id AND o.user_id=v.user_id WHERE v.user_id=?
"""
                        : """
SELECT v.id,v.shop_id,v.product_title,v.status,v.pay_amount,v.after_sale_status,
       v.quantity,v.payment_expire_time FROM voucher_order v
WHERE v.user_id=?
""";
        var args = new ArrayList<Object>();
        args.add(user);
        if (q.shopId() != null) {
            sql += " AND v.shop_id=?";
            args.add(parseId(q.shopId()));
        }
        if (q.targetId() != null) {
            sql += " AND v.id=?";
            args.add(parseId(q.targetId()));
        }
        if (wallet) {
            if (q.targetId() == null)
                sql +=
                        " AND v.status IN ('UNUSED','PARTIALLY_USED') AND v.remaining_use_count>0"
                            + " AND (v.valid_begin_time IS NULL OR v.valid_begin_time<=NOW()) AND"
                            + " (v.expire_time IS NULL OR v.expire_time>NOW())";
            if ("EXPIRING".equals(q.filter()))
                sql += " AND v.expire_time<=TIMESTAMPADD(DAY,7,NOW())";
            sql += " ORDER BY v.expire_time IS NULL,v.expire_time,v.id DESC LIMIT 10";
        } else {
            if ("PENDING".equals(q.filter())) sql += " AND v.status='PENDING_PAYMENT'";
            if ("PAID".equals(q.filter())) sql += " AND v.pay_time IS NOT NULL";
            if ("YESTERDAY".equals(q.filter()))
                sql +=
                        " AND v.create_time>=TIMESTAMPADD(DAY,-1,CURDATE()) AND"
                                + " v.create_time<CURDATE()";
            sql += " ORDER BY v.create_time DESC,v.id DESC LIMIT 10";
        }
        return db.query(
                sql,
                (rs, n) ->
                        new Card(
                                wallet ? "VOUCHER" : "ORDER",
                                rs.getString(1),
                                rs.getString(2),
                                rs.getString(3),
                                wallet ? voucherDetail(rs) : orderDetail(rs),
                                wallet ? null : rs.getObject("pay_amount", Long.class),
                                null,
                                null),
                args.toArray());
    }

    private String voucherDetail(ResultSet rs) throws SQLException {
        var expiry = rs.getTimestamp("expire_time");
        return label(rs.getString("status")) + " · 剩余 " + rs.getInt("remaining_use_count") + " 次 · "
                + (expiry == null ? "长期有效" : displayTime(expiry) + " 到期");
    }

    private String orderDetail(ResultSet rs) throws SQLException {
        String status = rs.getString("status");
        String afterSale = rs.getString("after_sale_status");
        var deadline = rs.getTimestamp("payment_expire_time");
        return label(status) + " · " + rs.getInt("quantity") + " 份"
                + ("PENDING_PAYMENT".equals(status) && deadline != null ? " · 支付截止 " + displayTime(deadline) : "")
                + ("NONE".equals(afterSale) ? "" : " · 售后：" + label(afterSale));
    }

    private String displayTime(java.sql.Timestamp timestamp) {
        return timestamp.toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private String label(String s) {
        return switch (s) {
            case "PENDING_PAYMENT" -> "待支付";
            case "PAID" -> "已支付";
            case "CANCELED" -> "已取消";
            case "COMPLETED" -> "已完成";
            case "REFUNDED" -> "已退款";
            case "PARTIALLY_REFUNDED" -> "部分已退";
            case "APPLYING" -> "申请中";
            case "UNDER_REVIEW" -> "审核中";
            case "APPROVED" -> "已通过";
            case "REJECTED" -> "已拒绝";
            case "REFUNDING" -> "退款中";
            case "REFUND_FAILED" -> "退款失败";
            case "CLOSED" -> "已关闭";
            case "NOT_STARTED" -> "未生效";
            case "UNUSED" -> "未使用";
            case "PARTIALLY_USED" -> "部分使用";
            case "USED" -> "已使用";
            case "EXPIRED" -> "已过期";
            default -> s;
        };
    }

    private String storedEpoch(ResultSet row) throws SQLException {
        var metadata = row.getMetaData();
        for (int i = 1; i <= metadata.getColumnCount(); i++) {
            if ("assistant_epoch".equalsIgnoreCase(metadata.getColumnLabel(i))) return row.getString(i);
        }
        // 原表的成功记录必须可查，缺列的待确认记录不得执行。
        return null;
    }

    private Action row(ResultSet r) throws SQLException {
        String status = r.getString("status");
        return new Action(
                r.getString("action_id"),
                r.getString("session_id"),
                r.getLong("context_version"),
                storedEpoch(r),
                r.getString("action_type"),
                r.getLong("target_id"),
                r.getLong("shop_id"),
                r.getString("title"),
                r.getInt("quantity"),
                r.getLong("pay_amount"),
                r.getBoolean("expired") && "PENDING".equals(status) ? "EXPIRED" : status,
                r.getString("result_order_id"),
                r.getTimestamp("expires_at").toInstant().toString());
    }

    private Action load(long user, String id) {
        return db
                .query(
                        "SELECT *,expires_at<=CURRENT_TIMESTAMP expired FROM voice_trade_action"
                                + " WHERE user_id=? AND action_id=?",
                        (rs, n) -> row(rs),
                        user,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> BusinessException.notFound("VOICE_NOT_FOUND", "找不到确认卡"));
    }

    private Card card(Action a) {
        if (!"PENDING".equals(a.status())) throw stale();
        String target = Long.toString(a.target());
        boolean buy = "BUY".equals(a.type());
        String detail =
                (buy ? "购买" : "取消订单 · 尾号" + target.substring(Math.max(0, target.length() - 6)))
                        + " · "
                        + a.qty()
                        + " 份";
        return new Card(
                buy ? "ORDER_PREVIEW" : "CANCEL_PREVIEW",
                target,
                Long.toString(a.shop()),
                a.title(),
                detail,
                a.amount(),
                a.id(),
                a.expires());
    }

    private BusinessException stale() {
        return BusinessException.conflict("VOICE_STALE", "卡片已失效，请重新查询");
    }

    private BusinessException disabled() {
        return new BusinessException(503, "VOICE_DISABLED", "助手交易暂未开放");
    }

    /** 点击时仅接受操作编号和会话标识，交易参数取自服务端。 */
    public Outcome confirm(String id, String session) {
        long user = owner();
        var a = load(user, id);
        if (!a.session().equals(session)) throw stale();
        if ("SUCCEEDED".equals(a.status())) return outcome(id);
        if (!enabled) throw disabled();
        if (!"BUY".equals(a.type()) && !"CANCEL".equals(a.type())) throw stale();
        if (!"PENDING".equals(a.status())) throw stale();
        try {
            if (a.epoch() == null || !a.epoch().equals(requireEpoch(user, session, a.version()))) throw stale();
            var action = new VoiceCommit(db, id, user, a.amount(), a.shop(), a.title(), a.qty(),
                    lease, session, a.version(), a.epoch());
            if ("BUY".equals(a.type())) orders.create(a.target(), a.qty(), "voice-" + id, action);
            else cancel.cancel(a.target(), action);
        } catch (BusinessException e) {
            if ("SUCCEEDED".equals(load(user, id).status())) return outcome(id);
            if (Set.of(
                            "VOICE_STALE",
                            "VOICE_DISABLED",
                            "VOICE_QUOTE_CHANGED",
                            "ORDER_STATUS_CONFLICT",
                            "VOUCHER_PRICE_CHANGED",
                            "VOUCHER_PURCHASE_LIMIT_REACHED",
                            "VOUCHER_OUT_OF_STOCK",
                            "VOUCHER_PRODUCT_NOT_AVAILABLE",
                            "VOUCHER_PRODUCT_NOT_FOUND")
                    .contains(e.code()))
                db.update(
                        "UPDATE voice_trade_action SET status='REJECTED' WHERE action_id=? AND"
                                + " user_id=? AND status='PENDING'",
                        id,
                        user);
            throw e;
        }
        return outcome(id);
    }

    /** 返回当前订单状态，不将一次提交成功误报为已支付。 */
    public Outcome outcome(String id) {
        long user = owner();
        var a = load(user, id);
        String status =
                a.orderId() == null
                        ? null
                        : db.queryForObject(
                                "SELECT status FROM voucher_order WHERE user_id=? AND id=?",
                                String.class,
                                user,
                                a.orderId());
        return new Outcome(id, a.status(), a.orderId(), status);
    }
}
