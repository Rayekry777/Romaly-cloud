package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.RedemptionFinancialContextRepository;

import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;

/** finance核销查询只提供当前资金事实，不编排交易，也不改变退款/结算状态。 */
@Service
public class RedemptionFinancialContextService {
    private final RedemptionFinancialContextRepository repository;
    public RedemptionFinancialContextService(RedemptionFinancialContextRepository repository) { this.repository = repository; }

    /** 完整校验有界引用后执行单条查询，同券多次核销允许，同核销重复或ID溢出拒绝。 */
    public List<RedemptionFinancialContext> query(RedemptionFinancialContextQuery query) {
        if (query == null || query.items() == null || query.items().isEmpty() || query.items().size()>100) throw invalid();
        var ids = new HashSet<String>();
        for (var item : query.items()) {
            if (item == null || !positive(item.redemptionId()) || !positive(item.voucherId()) || !ids.add(item.redemptionId())) throw invalid();
        }
        return repository.find(query.items());
    }
    private boolean positive(String value) {
        try { return value != null && value.matches("[1-9][0-9]{0,18}") && Long.parseLong(value)>0; }
        catch (NumberFormatException ignored) { return false; }
    }
    private FinanceBusinessException invalid() {
        return FinanceBusinessException.badRequest("INVALID_REDEMPTION_REFERENCES","核销引用必须为1至100项不重复的有效Long ID");
    }
}
