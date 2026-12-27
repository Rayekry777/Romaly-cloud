package com.roamly.trade.controller.internal;

import com.roamly.trade.repository.LearningHistoryRepository;

import io.swagger.v3.oas.annotations.Hidden;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 仅授权身份服务在解析本人登录态后读取分类摘要，网关不可路由。 */
@RestController
@Hidden
@RequiredArgsConstructor
public class LearningHistoryController {
    private final LearningHistoryRepository history;

    @GetMapping("/internal/v1/learning/users/{userId}/usage")
    public List<LearningHistoryRepository.Use> recent(@PathVariable long userId) {
        return history.recent(userId);
    }
}
