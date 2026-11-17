package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.repository.RedemptionListQueryRepository;
import com.roamly.trade.security.RedemptionFinancialAuthority;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.trade.repository.RedemptionDetailQueryRepository.RedemptionRow;
import com.roamly.trade.repository.RedemptionListQueryRepository.Filter;
import com.roamly.trade.repository.RedemptionListQueryRepository.Cursor;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 完整候选先按finance事实筛选，再计数分页；展示统一使用核销详情快照口径。 */
@Service
public class RedemptionListQueryService {
    private static final int BATCH_SIZE = 100;
    private static final Set<String> STATUSES = Set.of("ALL", "REDEEMED", "REVERSIBLE", "REVERSED", "REFUNDED");
    private final TradeAuthorityGateway merchants;
    private final TradeAdminAuthorityService admins;
    private final RedemptionListQueryRepository repository;
    private final RedemptionFinancialAuthority finance;
    private final RedemptionDetailQueryService details;

    public RedemptionListQueryService(TradeAuthorityGateway merchants, TradeAdminAuthorityService admins,
            RedemptionListQueryRepository repository, RedemptionFinancialAuthority finance,
            RedemptionDetailQueryService details) {
        this.merchants = merchants;
        this.admins = admins;
        this.repository = repository;
        this.finance = finance;
        this.details = details;
    }

    /** 查询当前门店核销，保留经营门禁、分页、时间范围、状态和关键词的校验顺序。 */
    public PageResult<VoucherRedemptionVO> merchant(String status, String keyword,
            LocalDateTime from, LocalDateTime to, int page, int size) {
        var authority = merchants.requireMerchantRedemptionReader();
        validatePage(page, size);
        if (from != null && to != null && !from.isBefore(to)) {
            throw BusinessException.badRequest("INVALID_REDEMPTION_RANGE", "开始时间必须早于结束时间");
        }
        String state = status == null ? "ALL" : status.trim().toUpperCase(Locale.ROOT);
        if (state.isEmpty()) state = "ALL";
        if (!STATUSES.contains(state)) {
            throw BusinessException.badRequest("INVALID_REDEMPTION_STATUS", "核销筛选状态无效");
        }
        String search = keyword == null ? null : keyword.trim();
        if (search != null && !search.isBlank() && search.length() > 120) {
            throw BusinessException.badRequest("INVALID_REDEMPTION_KEYWORD", "搜索关键词不能超过120个字符");
        }
        if (search != null && search.isBlank()) search = null;
        var filter = new Filter(Long.valueOf(authority.shopId()), state, search, from, to);
        return Set.of("REDEEMED", "REVERSIBLE", "REFUNDED").contains(state)
                ? financialPage(filter, page, size) : ordinaryPage(filter, page, size);
    }

    /** 管理员仅需TRADE_READ；不额外增加退款或资金读取权限。 */
    public PageResult<VoucherRedemptionVO> admin(int page, int size) {
        admins.current();
        validatePage(page, size);
        return ordinaryPage(new Filter(null, null, null, null, null), page, size);
    }

    private PageResult<VoucherRedemptionVO> ordinaryPage(Filter filter, int page, int size) {
        long total = repository.count(filter);
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new PageResult<>(List.of(), page, size, total);
        var rows = repository.page(filter, offset, size);
        if (rows.isEmpty()) return new PageResult<>(List.of(), page, size, total);
        return new PageResult<>(details.views(rows, financialContexts(rows)), page, size, total);
    }

    private PageResult<VoucherRedemptionVO> financialPage(Filter filter, int page, int size) {
        long requestedOffset = ((long) page - 1) * size;
        Cursor cursor = null;
        long total = 0L;
        var selected = new ArrayList<RedemptionRow>(size);
        var selectedContexts = new LinkedHashMap<String, RedemptionFinancialContext>();
        while (true) {
            var rows = repository.candidates(filter, cursor);
            if (rows.isEmpty()) break;
            var contexts = financialContexts(rows);
            for (var row : rows) {
                var context = contexts.get(row.id());
                boolean matches = switch (filter.status()) {
                    case "REDEEMED" -> !context.anyRefundSucceeded();
                    // 单体列表仅排除历史成功退款及结算，不以最新活动退款筛选。
                    case "REVERSIBLE" -> !context.anyRefundSucceeded() && !context.settled();
                    case "REFUNDED" -> context.anyRefundSucceeded();
                    default -> throw new IllegalStateException("Unexpected financial filter");
                };
                if (!matches) continue;
                if (total >= requestedOffset && selected.size() < size) {
                    selected.add(row);
                    selectedContexts.put(row.id(), context);
                }
                total++;
            }
            var last = rows.getLast();
            cursor = new Cursor(last.redeemedTime(), Long.valueOf(last.id()));
            if (rows.size() < BATCH_SIZE) break;
        }
        return new PageResult<>(selected.isEmpty() ? List.of() : details.views(selected, selectedContexts),
                page, size, total);
    }

    private Map<String, RedemptionFinancialContext> financialContexts(List<RedemptionRow> rows) {
        return finance.read(rows.stream()
                .map(row -> new RedemptionFinancialReference(row.id(), row.voucherId())).toList());
    }

    private static void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.badRequest("INVALID_PAGE", "page必须大于等于1，size必须在1至100之间");
        }
    }
}
