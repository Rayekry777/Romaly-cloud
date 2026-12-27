package com.roamly.identity.service;

import com.roamly.identity.dto.AgentMemory.*;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.repository.AgentMemoryRepository;
import com.roamly.identity.repository.AgentMemoryRepository.State;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;

/** 本人偏好按来源合并，历史消费仅用当前有效事实，不复制交易或缓存用户原话。 */
@Service
@RequiredArgsConstructor
public class AgentMemoryService {
    private final AgentMemoryRepository repository;
    private final AgentLearningFacts facts;

    /** 助手只能获得白名单标签和值。 */
    public Map<String, String> read(long uid) {
        return read(uid, 365);
    }

    /** 仅在助手读取时应用当前保留窗口，不修改用户保存的偏好或遗忘水位。 */
    public Map<String, String> read(long uid, int retentionDays) {
        if (retentionDays < 1 || retentionDays > 365)
            throw BusinessException.badRequest("INVALID_RETENTION", "记忆保留期限无效");
        var history = history(uid);
        long cutoff = System.currentTimeMillis() - Duration.ofDays(retentionDays).toMillis();
        var current = repository.locked(uid, state -> snapshot(uid, state, history, cutoff));
        if (!current.learningEnabled()) return Map.of("__disabled", "true");
        var result = new LinkedHashMap<String, String>();
        for (Item item : current.items()) result.put(item.label(), item.value());
        return result;
    }

    /** 每次按当前交易状态重算，退款和冲正不会残留为长期偏好。 */
    public View view(long uid) {
        var history = history(uid);
        return repository.locked(uid, state -> snapshot(uid, state, history));
    }

    /** 只接受白名单完整句，使用原始轮次时间抵御删除后的迟到重试。 */
    public void express(long uid, String eventId, String text, long occurredAtEpochMillis) {
        var choice = MemoryPolicy.explicit(text);
        long now = System.currentTimeMillis();
        if (choice == null
                || eventId == null
                || !eventId.matches("[A-Za-z0-9_.:-]{1,128}")
                || occurredAtEpochMillis > now
                || occurredAtEpochMillis < now - Duration.ofMinutes(30).toMillis()) return;
        repository.locked(
                uid,
                state -> {
                    if (!state.enabled() || occurredAtEpochMillis <= state.cutoff()) return false;
                    for (var item : repository.saved(uid)) {
                        if (choice.key().equals(item.key())
                                && ("USER".equals(item.source())
                                        || item.at() >= occurredAtEpochMillis)) return false;
                    }
                    if (!repository.record(uid, "SPEECH", eventId, null, occurredAtEpochMillis, 1))
                        return false;
                    var next = repository.advance(uid, state, true, state.cutoff());
                    repository.save(
                            uid,
                            choice.key(),
                            choice.value(),
                            "SPEECH",
                            next.version(),
                            occurredAtEpochMillis);
                    return true;
                });
    }

    /** 编辑优先于所有推测；单项删除清除证据并挡住迟到记录。 */
    public View change(long uid, String id, String value, long version) {
        if (!MemoryPolicy.valid(id, value))
            throw BusinessException.badRequest("INVALID_MEMORY", "偏好项或值不合法");
        var history = history(uid);
        return repository.locked(
                uid,
                state -> {
                    check(state, version);
                    if (snapshot(uid, state, history).items().stream()
                            .noneMatch(item -> item.id().equals(id)))
                        throw BusinessException.notFound("MEMORY_NOT_FOUND", "偏好已不存在，请刷新");
                    State next = repository.advance(uid, state, state.enabled(), state.cutoff());
                    if (value == null) repository.forget(uid, id);
                    repository.save(
                            uid,
                            id,
                            value,
                            value == null ? "REMOVED" : "USER",
                            next.version(),
                            System.currentTimeMillis());
                    return snapshot(uid, next, history);
                });
    }

    /** 清空保留收藏。暂停不收集，恢复后只学习新发生的行为。 */
    public View configure(long uid, Boolean enabled, long version) {
        var previous =
                Boolean.TRUE.equals(enabled) ? history(uid) : List.<MemoryPolicy.Evidence>of();
        return repository.locked(
                uid,
                state -> {
                    check(state, version);
                    if (enabled == null) repository.forget(uid, null);
                    boolean target = enabled == null ? state.enabled() : enabled;
                    State next =
                            enabled != null && target == state.enabled()
                                    ? state
                                    : repository.advance(
                                            uid, state, target, System.currentTimeMillis());
                    return snapshot(uid, next, previous);
                });
    }

    /** 仅列出登录用户的收藏引用。 */
    public Favorites favorites(long uid) {
        return new Favorites(repository.favorites(uid));
    }

    /** 收藏先校验门店，取消收藏即使店铺下线也可执行。 */
    public Favorites favorite(long uid, long shop, boolean add) {
        long now = System.currentTimeMillis();
        String key = add ? facts.target("SHOP", shop) : null;
        return repository.locked(
                uid,
                state -> {
                    if (repository.favorite(uid, shop, add, now)) {
                        if (add && key != null && state.enabled() && now > state.cutoff())
                            repository.record(uid, "FAVORITE", Long.toString(shop), key, now, 90);
                        repository.advance(uid, state, state.enabled(), state.cutoff());
                    }
                    return favorites(uid);
                });
    }

    /** 客户端只提交引用；由可公开读取的目标决定弱信号类别。 */
    public Receipt browse(long uid, Signal input) {
        long now = System.currentTimeMillis();
        if (!repository.state(uid).enabled()) return new Receipt(false);
        long target;
        try {
            target = Long.parseLong(input.targetId());
        } catch (NumberFormatException ex) {
            throw BusinessException.badRequest("INVALID_TARGET", "目标编号不合法");
        }
        String key = facts.target(input.targetType(), target);
        if (key == null) return new Receipt(false);
        return repository.locked(
                uid,
                state -> {
                    if (!state.enabled() || now <= state.cutoff()) return new Receipt(false);
                    boolean added = repository.record(uid, "VIEW", input.eventId(), key, now, 30);
                    if (added) repository.advance(uid, state, true, state.cutoff());
                    return new Receipt(added);
                });
    }

    private List<MemoryPolicy.Evidence> history(long uid) {
        return repository.state(uid).enabled() ? facts.used(uid) : List.of();
    }

    private View snapshot(long uid, State state, List<MemoryPolicy.Evidence> history) {
        return snapshot(uid, state, history, 0L);
    }

    private View snapshot(long uid, State state, List<MemoryPolicy.Evidence> history, long cutoff) {
        long now = System.currentTimeMillis();
        var saved =
                repository.saved(uid).stream()
                        .map(
                                s ->
                                        new MemoryPolicy.Saved(
                                                s.key(),
                                                s.at() <= cutoff && "SPEECH".equals(s.source()) ? null : s.value(),
                                                s.source(),
                                                s.at(),
                                                s.forgotten()))
                        .toList();
        var signals = new ArrayList<MemoryPolicy.Evidence>();
        if (state.enabled()) {
            signals.addAll(history);
            for (var e : repository.evidence(uid, now))
                signals.add(new MemoryPolicy.Evidence(e.source(), e.key(), e.at()));
        }
        return new View(
                state.version(),
                state.enabled(),
                MemoryPolicy.items(saved, signals, Math.max(state.cutoff(), cutoff), state.version(), now));
    }

    private static void check(State current, long version) {
        if (current.version() != version)
            throw BusinessException.conflict("MEMORY_STALE", "记忆已变更，请刷新后重试");
    }
}
