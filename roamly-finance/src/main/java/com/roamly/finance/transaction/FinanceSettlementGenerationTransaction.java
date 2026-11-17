package com.roamly.finance.transaction;

import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在一个短本地事务中锁定账本并创建不可变结算批次。 */
@Component
public class FinanceSettlementGenerationTransaction {
    private final FinanceSettlementCommandRepository settlements;
    private final IdentifierGenerator identifiers;
    private final Clock clock;
    private final String mockScenario;

    public FinanceSettlementGenerationTransaction(FinanceSettlementCommandRepository settlements,
            IdentifierGenerator identifiers, Clock clock,
            @Value("${ray.settlement.mock.outcome:SUCCESS}") String mockScenario) {
        this.settlements = settlements; this.identifiers = identifiers; this.clock = clock;
        this.mockScenario = mockScenario;
    }

    /** 已有同门店同日期批次时复用；没有候选账本时不创建空批次。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GenerationResult generate(long shopId, LocalDate settlementDate) {
        var existing = settlements.findByShopAndDate(shopId, settlementDate);
        if (existing != null) return new GenerationResult(existing.id(), false);
        LocalDateTime from = settlementDate.minusDays(1).atStartOfDay();
        LocalDateTime to = settlementDate.atStartOfDay();
        List<FinanceSettlementCommandRepository.LedgerEntry> entries =
                settlements.lockEligibleEntries(shopId, from, to);
        if (entries.isEmpty()) return new GenerationResult(0, false);
        long total = entries.stream().mapToLong(this::settlementAmount).sum();
        long batchId = identifiers.nextId(this).longValue();
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        settlements.insertBatch(batchId, shopId, settlementDate, total, now);
        for (var entry : entries) {
            settlements.insertItem(identifiers.nextId(this).longValue(), batchId,
                    entry.id(), settlementAmount(entry));
        }
        long attemptId = identifiers.nextId(this).longValue();
        settlements.insertAttempt(attemptId, batchId,
                "settlement:" + shopId + ":" + settlementDate, total, mockScenario);
        return new GenerationResult(batchId, true);
    }

    /** 单体金额方向的等价映射；历史账本值不被修改。 */
    long settlementAmount(FinanceSettlementCommandRepository.LedgerEntry entry) {
        return switch (entry.entryType()) {
            case "SERVICE_FEE_RECOGNIZED", "COMMISSION_RECOGNIZED" ->
                    -Math.abs(entry.amount());
            case "SERVICE_FEE_REVERSED", "COMMISSION_REVERSED", "SERVICE_FEE_REFUNDED" ->
                    Math.abs(entry.amount());
            default -> entry.amount() > 0 && "DEBIT".equals(entry.accountSide())
                    ? -entry.amount() : entry.amount();
        };
    }

    public record GenerationResult(long batchId, boolean created) {}
}
