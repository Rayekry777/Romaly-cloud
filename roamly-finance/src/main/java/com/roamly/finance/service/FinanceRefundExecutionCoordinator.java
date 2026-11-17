package com.roamly.finance.service;

import com.roamly.finance.repository.FinanceRefundRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 将RocketMQ唤醒与XXL-JOB扫描统一收敛到同一租约Worker。 */
@Service
public class FinanceRefundExecutionCoordinator {
    private final FinanceRefundRepository refunds;
    private final FinanceRefundExecutionWorker worker;
    private final Clock clock;
    private final String workerId = "finance-" + UUID.randomUUID();

    /** 创建数据库租约作为最终执行权的协调器。 */
    public FinanceRefundExecutionCoordinator(FinanceRefundRepository refunds,
            FinanceRefundExecutionWorker worker, Clock clock) {
        this.refunds = refunds; this.worker = worker; this.clock = clock;
    }

    /** 按退款ID处理当前可运行尝试，消息重复不会绕过租约。 */
    public int wake(long refundId) { return execute(refundId, 20); }

    /** 扫描有限批次到期任务，补偿消息丢失与Worker崩溃。 */
    public int scan(int limit) { return execute(0, Math.max(1, Math.min(100, limit))); }

    private int execute(long refundId, int limit) {
        int executed = 0;
        for (long attemptId : refunds.findRunnableAttemptIds(refundId, limit,
                LocalDateTime.now(clock))) {
            if (worker.execute(attemptId, workerId)) executed++;
        }
        return executed;
    }
}
