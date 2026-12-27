package com.roamly.voice.service;

import com.alibaba.dashscope.aigc.generation.*;
import com.alibaba.dashscope.common.Message;
import com.google.gson.Gson;
import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.Dialogue.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.*;

/** 模型仅提取参数，不接触交易工具、用户凭证或业务返回原文。 */
@Component
@lombok.extern.slf4j.Slf4j
public class IntentModel {
    private static final Gson JSON = new Gson();
    private static final Set<String> TYPES =
            Set.of(
                    "SHOPS",
                    "MORE",
                    "POSTS",
                    "REVIEWS",
                    "PRODUCTS",
                    "COMPARE",
                    "ORDERS",
                    "WALLET",
                    "BUY",
                    "CANCEL",
                    "HELP");

    @Value("${voice.api-key:}")
    private String key;

    @Value("${voice.model:qwen-plus}")
    private String model;

    @Value("classpath:voice/intent.txt")
    private org.springframework.core.io.Resource prompt;

    /** 只发本轮去敏文本和对象类型，超时后使用本地规则。 */
    public Intent classify(String text, State state) {
        var fallback = Dialogue.fallback(text);
        if (key == null || key.isBlank() || text.matches(".*(?:确认|撤回|算了|不买|不下单).*"))
            return fallback;
        try {
            String context = state.last.isEmpty() ? "无" : state.last.getFirst().kind();
            String system = prompt.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            String message = "上一列表类型=" + context + "；用户输入=" + text.replaceAll("[0-9]{6,}", "[编号]");
            var param =
                    GenerationParam.builder()
                            .model(model)
                            .apiKey(key)
                            .messages(
                                    List.of(
                                            Message.builder()
                                                    .role("system")
                                                    .content(system)
                                                    .build(),
                                            Message.builder()
                                                    .role("user")
                                                    .content(message)
                                                    .build()))
                            .resultFormat("message")
                            .build();
            var future =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return new Generation()
                                            .call(param)
                                            .getOutput()
                                            .getChoices()
                                            .getFirst()
                                            .getMessage()
                                            .getContent();
                                } catch (Exception e) {
                                    throw new CompletionException(e);
                                }
                            });
            String response = future.get(5, TimeUnit.SECONDS);
            Intent i =
                    JSON.fromJson(
                            response.substring(
                                    response.indexOf('{'), response.lastIndexOf('}') + 1),
                            Intent.class);
            if (!TYPES.contains(i.name())
                    || "HELP".equals(i.name())
                    || i.keyword() != null && i.keyword().length() > 60
                    || i.budgetYuan() < 0
                    || i.budgetYuan() > 1000000
                    || i.people() < 0
                    || i.people() > 99) return fallback;
            if (("BUY".equals(i.name()) || "CANCEL".equals(i.name()))
                    && !i.name().equals(fallback.name())) return fallback;
            return new Intent(
                    i.name(),
                    i.keyword(),
                    fallback.index() > 0 ? fallback.index() : i.index(),
                    fallback.quantity() > 0 ? fallback.quantity() : i.quantity(),
                    i.category(),
                    i.budgetYuan(),
                    i.people(),
                    i.sort());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("[语音助手] 意图识别回退，原因={}", e.getClass().getSimpleName());
            return fallback;
        }
    }
}
