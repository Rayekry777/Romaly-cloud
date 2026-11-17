package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceLedgerRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.finance.dto.CommissionRuleUpdateDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.CommissionRuleVO;
import com.roamly.finance.vo.FundLedgerEntryVO;
import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 管理端服务费规则、不可变账本和平台资金摘要。 */
@Service
public class AdminFinanceService {
    static final String PERMISSION = "COMMISSION_MANAGE";
    private static final String COMMAND = "ADMIN_COMMISSION_RULE_UPDATE";
    private static final int DEFAULT_RATE_BPS = 500;
    private final FinanceAdminAuthorityService authorities;
    private final FinanceLedgerRepository repository;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public AdminFinanceService(FinanceAdminAuthorityService authorities,
            FinanceLedgerRepository repository, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, IdentifierGenerator identifiers,
            JsonMapper json, Clock clock) {
        this(authorities, repository, new JdbcCommandDeduplication(jdbc, transactions),
                identifiers, json, clock);
    }

    AdminFinanceService(FinanceAdminAuthorityService authorities,
            FinanceLedgerRepository repository, JdbcCommandDeduplication commands,
            IdentifierGenerator identifiers, JsonMapper json, Clock clock) {
        this.authorities = authorities;
        this.repository = repository;
        this.commands = commands;
        this.identifiers = identifiers;
        this.json = json;
        this.clock = clock;
    }

    /** 查询平台默认或指定门店的最新服务费规则。 */
    public CommissionRuleVO rule(String shopId) {
        authorities.current(PERMISSION);
        Long scope = parseOptionalId(shopId);
        FinanceLedgerRepository.Rule rule = repository.findLatestRule(scope);
        if (rule == null) {
            return new CommissionRuleVO(null, scope == null ? null : scope.toString(),
                    DEFAULT_RATE_BPS, now(), null, 0);
        }
        return view(rule);
    }

    /** 以版本和幂等键追加新规则，保留历史规则用于履约时点追溯。 */
    public CommissionRuleVO update(String shopId, CommissionRuleUpdateDTO request,
            String idempotencyKey) {
        authorities.current(PERMISSION);
        Long scope = parseOptionalId(shopId);
        String fingerprint = sha256((scope == null ? "DEFAULT" : scope) + "|"
                + request.rateBps() + "|" + request.version());
        try {
            JsonNode result = commands.execute("admin", COMMAND, idempotencyKey, fingerprint,
                    () -> appendRule(scope, request));
            return view(result);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict(
                    "COMMISSION_RULE_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同服务费规则请求");
        }
    }

    /** 稳定倒序分页读取不可变资金账本。 */
    public PageResult<FundLedgerEntryVO> ledger(int page, int size) {
        authorities.current(PERMISSION);
        FinanceLedgerRepository.LedgerPage result = repository.findLedger(page, size);
        return new PageResult<>(result.items().stream().map(this::view).toList(),
                page, size, result.total());
    }

    /** 汇总平台冻结、履约、服务费和退款资金。 */
    public MerchantFinanceSummaryVO summary() {
        authorities.current(PERMISSION);
        FinanceLedgerRepository.Summary result = repository.summarize();
        long net = result.recognizedAmount() - result.serviceFeeAmount();
        return new MerchantFinanceSummaryVO(result.frozenAmount(), result.recognizedAmount(),
                result.serviceFeeAmount(), net, result.refundedAmount(), net, 0L);
    }

    private JsonNode appendRule(Long scope, CommissionRuleUpdateDTO request) {
        FinanceLedgerRepository.Rule previous = repository.lockLatestRule(scope);
        int currentVersion = previous == null ? 0 : previous.version();
        if (currentVersion != request.version()) {
            throw FinanceBusinessException.conflict(
                    "COMMISSION_RULE_VERSION_CONFLICT", "服务费规则已更新，请刷新后重试");
        }
        LocalDateTime effectiveFrom = now();
        if (previous != null && previous.effectiveTo() == null
                && repository.closeRule(previous.id(), previous.version(), effectiveFrom) != 1) {
            throw FinanceBusinessException.conflict(
                    "COMMISSION_RULE_VERSION_CONFLICT", "服务费规则已更新，请刷新后重试");
        }
        long id = identifiers.nextId(this).longValue();
        int nextVersion = currentVersion + 1;
        if (repository.insertRule(id, scope, request.rateBps(), effectiveFrom,
                nextVersion) != 1) {
            throw new IllegalStateException("Commission rule insert returned no row");
        }
        return json.createObjectNode().put("id", Long.toString(id))
                .put("shopId", scope == null ? null : scope.toString())
                .put("rateBps", request.rateBps())
                .put("effectiveFrom", effectiveFrom.toString())
                .putNull("effectiveTo").put("version", nextVersion);
    }

    private CommissionRuleVO view(FinanceLedgerRepository.Rule rule) {
        return new CommissionRuleVO(Long.toString(rule.id()), text(rule.shopId()),
                rule.rateBps(), rule.effectiveFrom(), rule.effectiveTo(), rule.version());
    }

    private CommissionRuleVO view(JsonNode node) {
        return new CommissionRuleVO(node.path("id").asString(), nullableText(node, "shopId"),
                node.path("rateBps").asInt(), LocalDateTime.parse(
                node.path("effectiveFrom").asString()),
                node.path("effectiveTo").isNull() ? null
                        : LocalDateTime.parse(node.path("effectiveTo").asString()),
                node.path("version").asInt());
    }

    private FundLedgerEntryVO view(FinanceLedgerRepository.LedgerEntry entry) {
        return new FundLedgerEntryVO(Long.toString(entry.id()), text(entry.shopId()),
                text(entry.orderId()), text(entry.voucherId()), entry.businessEventId(),
                entry.entryType(), entry.accountSide(), entry.amount(),
                entry.commissionRateBps(), entry.serviceFeeBaseAmount(), entry.occurredTime());
    }

    private Long parseOptionalId(String value) {
        if (value == null) return null;
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw FinanceBusinessException.badRequest(
                    "INVALID_ID", "shopId必须是正整数字符串");
        }
    }

    private String nullableText(JsonNode node, String name) {
        JsonNode value = node.path(name);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private String text(Long value) { return value == null ? null : value.toString(); }
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
