package com.roamly.finance.service;

import com.roamly.finance.repository.FinanceSettlementCommandRepository;
import com.roamly.finance.transaction.FinanceSettlementGenerationTransaction;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 生成前一自然日批次，并恢复待执行或租约过期的结算任务。 */
@Service
public class FinanceSettlementCoordinator {
    private final FinanceSettlementCommandRepository settlements;
    private final FinanceSettlementGenerationTransaction generation;
    private final FinanceSettlementExecutionWorker worker;
    private final Clock clock;
    private final String workerId = "settlement-" + UUID.randomUUID();

    public FinanceSettlementCoordinator(FinanceSettlementCommandRepository settlements,
            FinanceSettlementGenerationTransaction generation,
            FinanceSettlementExecutionWorker worker, Clock clock) {
        this.settlements = settlements; this.generation = generation;
        this.worker = worker; this.clock = clock;
    }

    /** 以settlementDate为批次日期，选取其前一自然日账本。 */
    public RunSummary run(LocalDate settlementDate, int limit) {
        int bounded = Math.max(1, Math.min(100, limit));
        LocalDateTime from = settlementDate.minusDays(1).atStartOfDay();
        LocalDateTime to = settlementDate.atStartOfDay();
        int created = 0, reused = 0;
        for (long shopId : settlements.findCandidateShopIds(from, to, bounded)) {
            try {
                var result = generation.generate(shopId, settlementDate);
                if (result.created()) created++;
                else if (result.batchId() > 0) reused++;
            } catch (DuplicateKeyException race) {
                // 门店日期和账本全局唯一约束是最终并发栅栏，另一任务已创建即视为复用。
                if (settlements.findByShopAndDate(shopId, settlementDate) != null) reused++;
                else throw race;
            }
        }
        int executed = 0;
        LocalDateTime now = LocalDateTime.now(clock);
        for (long attemptId : settlements.findRunnableAttemptIds(bounded, now)) {
            if (worker.execute(attemptId, workerId)) executed++;
        }
        return new RunSummary(created, reused, executed);
    }

    public record RunSummary(int created, int reused, int executed) {}
}
