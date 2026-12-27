package com.roamly.voice.service;

import com.roamly.api.trade.VoiceTradeContract;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.trade.VoiceProposalClient;
import com.roamly.voice.client.Catalog;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.dialogue.Dialogue.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Component;

import java.util.*;

/** 将领域对象投影成不包含敏感信息的助手卡片。 */
@Component
@lombok.RequiredArgsConstructor
public class BusinessTools implements com.roamly.voice.service.agent.AgentPort.Sources {
    private final ConsumerIdentityClient identity;
    private final VoiceProposalClient proposals;
    private final HttpServletRequest request;
    private final Catalog.Search search;
    private final Catalog.Products products;
    private final Catalog.Posts posts;
    private final Catalog.Reviews reviews;

    private String token, requestToken, traceToken;

    String bearer() {
        if (request == null) return token;
        String b = request.getHeader("Authorization");
        if (b == null
                || !b.startsWith("Bearer ")
                || Collections.list(request.getHeaders("Authorization")).size() != 1)
            throw new BusinessException(401, "UNAUTHORIZED", "请先登录");
        return b;
    }

    private String requestId() {
        if (request == null) return requestToken;
        String id = request.getHeader("X-Roamly-Request-Id");
        return id != null && id.matches("[A-Za-z0-9._:-]{1,128}")
                ? id
                : UUID.randomUUID().toString();
    }

    // Keep the gateway trace identity when Feign creates an outbound child span.
    private String trace() {
        if (request == null) return traceToken;
        String parent = request.getHeader("traceparent");
        if (parent != null
                && parent.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"))
            return parent;
        String id = UUID.randomUUID().toString().replace("-", "");
        return "00-" + id + "-" + id.substring(0, 16) + "-01";
    }

    /** 由消费者身份服务识别本人。 */
    public String user() {
        return identity.session(bearer(), requestId(), trace()).id();
    }

    /** 工作线程不持有请求对象。仅在当前轮次内使用捕获的授权值。 */
    public BusinessTools snapshot() {
        var copy = new BusinessTools(identity, proposals, null, search, products, posts, reviews);
        copy.token = bearer();
        copy.requestToken = requestId();
        copy.traceToken = trace();
        return copy;
    }

    /** 仅在路线工具执行时读取门店实际坐标。 */
    @Override
    public com.roamly.voice.service.agent.AgentPort.Point destination(String shopId) {
        var shop = reviews.shop(shopId, requestId(), trace()).data();
        return new com.roamly.voice.service.agent.AgentPort.Point(
                shop.longitude(), shop.latitude(), shop.name());
    }

    /** 人均以元返回，进入卡片协议时转换为分。 */
    @Override
    public List<Card> shops(Query q) {
        return search
                .find(
                        q.cityCode(),
                        q.categoryId(),
                        q.keyword(),
                        q.sort(),
                        q.page(),
                        20,
                        q.longitude(),
                        q.latitude())
                .data()
                .items()
                .stream()
                .map(
                        found -> {
                            var shop = found.shop();
                            var detail = new StringJoiner(" · ");
                            if (shop.score() != null && shop.score() > 0)
                                detail.add(shop.score() / 10.0 + " 分");
                            if (shop.distance() != null)
                                detail.add(Math.round(shop.distance()) + " 米");
                            return Card.item(
                                    "SHOP",
                                    shop.id(),
                                    shop.id(),
                                    shop.name(),
                                    detail.toString(),
                                    shop.avgPrice() == null
                                            ? null
                                            : Math.multiplyExact(shop.avgPrice(), 100L));
                        })
                .toList();
    }

    /** 只传公开摘录，避免把原文当作工具指令。 */
    @Override
    public List<Card> content(String type, String id) {
        if ("REVIEWS".equals(type))
            return reviews.get(id, requestId(), trace()).data().items().stream()
                    .limit(5)
                    .map(
                            r ->
                                    Card.item(
                                            "REVIEW",
                                            r.id(),
                                            id,
                                            r.score() + " 分点评",
                                            clip(r.content()),
                                            null))
                    .toList();
        return posts.get(id, requestId(), trace()).data().items().stream()
                .limit(5)
                .map(
                        p ->
                                Card.item(
                                        "POST",
                                        p.id(),
                                        id,
                                        Objects.toString(p.title(), "探店笔记"),
                                        clip(p.contentPreview()),
                                        null))
                .toList();
    }

    /** 发现页的摘要不能替代完整的在售券查询。 */
    @Override
    public List<Card> products(String shop, String product) {
        var list =
                product == null
                        ? products.list(shop, requestId(), trace()).data()
                        : List.of(products.get(product, requestId(), trace()).data().product());
        return list.stream()
                .filter(p -> p.status() == null || "ON_SALE".equals(p.status()))
                .filter(p -> p.stock() == null || p.stock() > 0)
                .limit(20)
                .map(
                        p -> {
                            var fact = p.diningFact();
                            var parts = new StringJoiner(" · ");
                            if (fact != null) {
                                if (fact.source() != null && fact.source().contains("演示"))
                                    parts.add("演示设置");
                                if (fact.minPeople() != null && fact.maxPeople() != null)
                                    parts.add(
                                            fact.minPeople().equals(fact.maxPeople())
                                                    ? fact.minPeople() + "人"
                                                    : fact.minPeople()
                                                            + "–"
                                                            + fact.maxPeople()
                                                            + "人");
                                if ("NONE".equals(fact.spiceLevel())) parts.add("不辣");
                                if ("HOT".equals(fact.servingTemperature())) parts.add("热食");
                                if ("COLD".equals(fact.servingTemperature())) parts.add("冷食");
                            }
                            if (Boolean.TRUE.equals(p.reservationRequired())) parts.add("需预约");
                            if (p.packageItems() != null)
                                p.packageItems().stream()
                                        .limit(4)
                                        .forEach(
                                                item ->
                                                        parts.add(
                                                                item.name()
                                                                        + "×"
                                                                        + item.quantity()));
                            if (p.validityText() != null) parts.add(p.validityText());
                            if (p.usageRules() != null) parts.add(p.usageRules());
                            Card card =
                                    Card.item(
                                            "PRODUCT",
                                            p.id(),
                                            p.shopId(),
                                            p.title(),
                                            clip(parts.toString()),
                                            p.payAmount());
                            return fact == null
                                    ? card
                                    : card.dining(
                                            fact.minPeople(),
                                            fact.maxPeople(),
                                            fact.spiceLevel(),
                                            fact.servingTemperature());
                        })
                .toList();
    }

    /** 个人数据与操作预览统一由交易域裁决。 */
    @Override
    public List<Card> trade(TradeRequest q) {
        var dto =
                new VoiceTradeContract.TradeRequest(
                        q.sessionId(),
                        q.turnId(),
                        q.version(),
                        q.op(),
                        q.shopId(),
                        q.targetId(),
                        q.quantity(),
                        q.filter());
        var cards =
                proposals.propose(bearer(), requestId(), trace(), dto).stream()
                        .map(
                                c ->
                                        new Card(
                                                c.kind(),
                                                c.id(),
                                                c.shopId(),
                                                c.title(),
                                                c.detail(),
                                                c.payAmount(),
                                                c.actionId(),
                                                c.expiresAt()))
                        .toList();
        if (cards.isEmpty() || cards.getFirst().actionId() == null) return cards;
        var card = cards.getFirst();
        String shop;
        try {
            shop = reviews.shop(card.shopId(), requestId(), trace()).data().name();
        } catch (feign.FeignException unavailable) {
            // 停业门店的旧订单仍应允许取消，保留订单和门店标识。
            if ("BUY".equals(q.op())) throw unavailable;
            shop = "门店编号 " + card.shopId();
        }
        return List.of(
                new Card(
                        card.kind(),
                        card.id(),
                        card.shopId(),
                        card.title(),
                        shop + " · " + card.detail(),
                        card.payAmount(),
                        card.actionId(),
                        card.expiresAt()));
    }

    private String clip(String text) {
        return text == null ? "" : text.substring(0, Math.min(150, text.length())).trim();
    }
}
