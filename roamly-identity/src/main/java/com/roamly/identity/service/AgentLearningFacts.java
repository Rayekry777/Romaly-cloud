package com.roamly.identity.service;

import com.roamly.identity.client.LearningCatalog;
import com.roamly.identity.exception.BusinessException;

import feign.FeignException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

import java.util.*;

/** 只从已公开可见的详情、已签名且限本人的核销查询派生特征。 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AgentLearningFacts {
    private final LearningCatalog.Shops shops;
    private final LearningCatalog.Products products;
    private final LearningCatalog.History history;

    /** 目标不可见时拒绝采集，调用失败也不会伪造收藏成功。 */
    public String target(String type, long id) {
        String request = UUID.randomUUID().toString();
        String trace =
                "00-"
                        + request.replace("-", "")
                        + "-"
                        + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                        + "-01";
        try {
            if ("PRODUCT".equals(type)) {
                var product = products.get(id, request, trace).data().product();
                String category = MemoryPolicy.category(product.title());
                if (category != null) return MemoryPolicy.categoryKey(category);
                id = Long.parseLong(product.shopId());
            }
            var shop = shops.get(id, request, trace).data();
            return feature(shop.name(), shop.typeId());
        } catch (FeignException.NotFound failure) {
            throw BusinessException.notFound("TARGET_NOT_FOUND", "目标不可见");
        } catch (RuntimeException failure) {
            throw new BusinessException(503, "CATALOG_UNAVAILABLE", "门店或商品暂不可用");
        }
    }

    /** 历史服务不可用时只忽略弱证据，不阻断用户编辑或产生凭空的推荐。 */
    public List<MemoryPolicy.Evidence> used(long uid) {
        try {
            return history.get(uid).stream()
                    .limit(100)
                    .filter(use -> MemoryPolicy.categoryKey(use.category()) != null)
                    .map(
                            use ->
                                    new MemoryPolicy.Evidence(
                                            "USED",
                                            MemoryPolicy.categoryKey(use.category()),
                                            use.at()))
                    .toList();
        } catch (RuntimeException failure) {
            log.warn("[助手学习] 有效消费摘要不可用，类型={}", failure.getClass().getSimpleName());
            return List.of();
        }
    }

    private String feature(String name, String typeId) {
        String category = MemoryPolicy.category(name);
        if (category == null)
            category =
                    switch (String.valueOf(typeId)) {
                        case "101" -> "正餐";
                        case "102" -> "小吃";
                        case "105" -> "烘焙";
                        case "203" -> "桌游";
                        case "206" -> "亲子";
                        case "3" -> "运动";
                        case "201", "202", "204", "205", "208" -> "休闲娱乐";
                        default -> null;
                    };
        return MemoryPolicy.categoryKey(category);
    }
}
