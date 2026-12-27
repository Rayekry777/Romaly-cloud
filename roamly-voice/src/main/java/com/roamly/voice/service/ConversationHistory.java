package com.roamly.voice.service;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.voice.client.ConversationClient;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.dialogue.Dialogue.Card;
import com.roamly.voice.service.dialogue.Dialogue.State;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;

/** 在临时对话和持久历史之间只传递经验证的展示字段。 */
@Component
@RequiredArgsConstructor
public class ConversationHistory {
    private final ConversationClient client;
    private final StringRedisTemplate redis;

    private static BusinessException conflict() {
        return BusinessException.conflict("CONVERSATION_CONFLICT", "对话已经更新，请刷新后重试");
    }

    private static <T> T call(java.util.function.Supplier<T> invocation) {
        try {
            return Objects.requireNonNull(invocation.get());
        } catch (feign.FeignException failure) {
            if (failure.status() == 404)
                throw new BusinessException(404, "CONVERSATION_NOT_FOUND", "对话不存在或已过期");
            if (failure.status() == 409) throw conflict();
            if (failure.status() == 401)
                throw new BusinessException(401, "UNAUTHORIZED", "请先登录");
            throw new BusinessException(503, "HISTORY_UNAVAILABLE", "历史未同步，请刷新后重试或使用临时对话");
        }
    }

    private void register(State s) {
        String index = "roamly-cloud:voice:history:" + s.owner + ":" + s.conversationId;
        redis.opsForSet().add(index, s.sessionId);
        redis.expire(index, Duration.ofHours(1));
    }

    private static List<Card> cards(List<DisplayCard> items) {
        return items.stream().map(c -> Card.item(c.kind(), c.id(), c.shopId(), c.title(), c.detail(), c.payAmount()))
                .toList();
    }

    /** 用已验证的本人历史重建当前条件，保留本次页面对象；不迁移原授权和坐标。 */
    public void restore(State s, String bearer, String conversationId, Long expectedRevision) {
        if (conversationId == null) return;
        if (expectedRevision == null || expectedRevision < 0) throw conflict();
        Snapshot snapshot = call(() -> client.lookup(bearer, new Lookup(conversationId, expectedRevision, true)));
        if (s.cityCode != null && !s.cityCode.isBlank() && !s.cityCode.equals(snapshot.cityCode()))
            throw BusinessException.conflict("CONVERSATION_CITY_CHANGED", "请先切换到该对话所在城市");
        s.conversationId = conversationId;
        s.historyRevision = snapshot.revision();
        s.historyGeneration = snapshot.generation();
        s.cityCode = snapshot.cityCode();
        register(s);
        s.shops = cards(snapshot.shops());
        Content latest = snapshot.latest();
        if (latest == null) return;
        s.last = cards(latest.cards());
        s.products = s.last.stream().filter(c -> "PRODUCT".equals(c.kind())).toList();
        Filters filters = latest.filters();
        if (filters == null) return;
        s.people = filters.people();
        s.budget = filters.budget();
        s.mildOnly = filters.mildOnly();
        s.perHead = filters.perHead();
        s.category = filters.category();
        if (s.shopId == null && s.productId == null && s.orderId == null && s.voucherId == null) {
            s.shopId = filters.shopId();
            s.productId = filters.productId();
        }
    }

    /** 复用、查询和发布前核实历史没有被其它设备更新或删除。 */
    public void check(State s, String bearer) {
        if (s.conversationId == null) return;
        Snapshot current = call(() -> client.lookup(bearer, new Lookup(s.conversationId, s.historyRevision, false)));
        if (current.generation() != s.historyGeneration) throw conflict();
    }

    /** 本人新轮才增加持久版本与代次。false 表示同一请求已被接受，必须查询原回答。 */
    public boolean begin(State s, String bearer, String turnId, String text, String supersedes) {
        if (s.conversationId == null) return true;
        register(s);
        String turnIndex = "roamly-cloud:voice:{" + s.sessionId + "}:history-turns";
        redis.opsForSet().add(turnIndex, turnId);
        redis.expire(turnIndex, Duration.ofHours(1));
        Accepted accepted = call(() -> client.begin(bearer,
                new Start(s.conversationId, s.historyRevision, turnId, text, supersedes)));
        if (!accepted.accepted()) return false;
        s.historyRevision = accepted.revision();
        s.historyGeneration = accepted.generation();
        return true;
    }

    /** 仅保存累计的已展示内容和当前筛选条件，不保存交易卡、核销码和登录凭据。 */
    public void save(State s, String bearer, String turnId, long seq, String text, List<Card> cards, String status) {
        if (s.conversationId == null) return;
        String resolved = switch (status) {
            case "CANCELLED", "STOPPED" -> "STOPPED";
            case "COMPLETED", "DONE" -> "DONE";
            case "FAILED", "ERROR" -> "FAILED";
            default -> "GENERATING";
        };
        var shown = cards.stream().filter(c -> c.actionId() == null
                && Set.of("SHOP", "PRODUCT", "REVIEW", "POST").contains(c.kind())).limit(20)
                .map(c -> new DisplayCard(c.kind(), c.id(), c.shopId(), c.title(), c.detail(), c.payAmount()))
                .toList();
        var filters = new Filters(s.people, s.budget, s.perHead, s.mildOnly, s.category, s.shopId, s.productId);
        long position = Math.max(0L, seq) * 2 + ("GENERATING".equals(resolved) ? 1 : 2);
        Progress data = new Progress(s.conversationId, turnId, s.historyGeneration, position, resolved,
                new Content(text, shown, filters));
        // 同一代次与序号可安全补写一次。只重试历史投递，绝不重放问题或交易。
        try {
            if (!call(() -> client.save(bearer, data))) throw conflict();
        } catch (BusinessException failure) {
            if (failure.status() != 503 || Thread.currentThread().isInterrupted()) throw failure;
            if (!call(() -> client.save(bearer, data))) throw conflict();
        }
    }
}
