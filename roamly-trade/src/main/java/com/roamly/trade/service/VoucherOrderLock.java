package com.roamly.trade.service;

import com.roamly.trade.exception.BusinessException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 在单个用户与商品维度串行下单，锁内仍由数据库唯一键做最终幂等兜底。 */
@Slf4j
@Component
public class VoucherOrderLock {
    private final RedissonClient redisson;
    private final Duration wait;

    public VoucherOrderLock(RedissonClient redisson,
            @Value("${ray.order.lock-wait:1s}") Duration wait) {
        this.redisson = redisson;
        this.wait = wait;
    }

    public <T> T execute(Long userId, Long productId, java.util.function.Supplier<T> action) {
        RLock lock;
        try {
            lock = redisson.getLock("roamly:lock:voucher-order:" + userId + ":" + productId);
        } catch (RuntimeException exception) {
            throw unavailable(exception);
        }
        boolean acquired;
        try {
            acquired = lock.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable(exception);
        } catch (RuntimeException exception) {
            throw unavailable(exception);
        }
        if (!acquired) {
            throw BusinessException.conflict("ORDER_REQUEST_BUSY", "订单正在处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) lock.unlock();
            } catch (RuntimeException exception) {
                log.warn("[团购下单] 释放用户商品锁失败，userId={}，productId={}，failureType={}",
                        userId, productId, exception.getClass().getSimpleName());
            }
        }
    }

    private BusinessException unavailable(Exception exception) {
        log.warn("[团购下单] 订单锁不可用，failureType={}", exception.getClass().getSimpleName());
        return new BusinessException(503, "ORDER_COORDINATION_UNAVAILABLE", "订单协调服务暂不可用，请稍后重试");
    }
}
