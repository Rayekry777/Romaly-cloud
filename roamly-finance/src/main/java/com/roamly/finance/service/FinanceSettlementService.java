package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSettlementRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceMerchantAuthorityService;
import com.roamly.finance.transaction.FinanceSettlementRetryTransaction;

import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.SettlementBatchVO;
import org.springframework.stereotype.Service;

/** 管理端结算查询与失败重试，以及商户端结算只读查询。 */
@Service
public class FinanceSettlementService {
    static final String PERMISSION = "SETTLEMENT_MANAGE";
    private final FinanceAdminAuthorityService admins;
    private final FinanceMerchantAuthorityService merchants;
    private final FinanceSettlementRepository repository;
    private final FinanceSettlementRetryTransaction retries;
    private final FinanceSettlementExecutionWorker worker;

    public FinanceSettlementService(FinanceAdminAuthorityService admins,
            FinanceMerchantAuthorityService merchants,
            FinanceSettlementRepository repository,
            FinanceSettlementRetryTransaction retries,
            FinanceSettlementExecutionWorker worker) {
        this.admins = admins;
        this.merchants = merchants;
        this.repository = repository;
        this.retries = retries;
        this.worker = worker;
    }

    /** 查询全部结算批次，必须实时具备结算管理权限。 */
    public PageResult<SettlementBatchVO> listAdmin(int page, int size) {
        admins.current(PERMISSION);
        return view(repository.findAll(page, size), page, size);
    }

    /** 查询管理端结算详情。 */
    public SettlementBatchVO getAdmin(long id) {
        admins.current(PERMISSION);
        return required(repository.findById(id));
    }

    /** 新幂等键创建渠道尝试；相同键只返回原批次结果。 */
    public SettlementBatchVO retryAdmin(long id, String idempotencyKey) {
        admins.current(PERMISSION);
        var retry = retries.prepare(id, idempotencyKey);
        if (retry.created()) worker.execute(retry.attemptId(), "admin-settlement-retry");
        return required(repository.findById(id));
    }

    /** 查询当前权威门店的结算批次。 */
    public PageResult<SettlementBatchVO> listMerchant(int page, int size) {
        long shopId = Long.parseLong(merchants.current().shopId());
        return view(repository.findByShop(shopId, page, size), page, size);
    }

    /** 查询当前权威门店的单个结算批次，跨店与不存在使用相同错误。 */
    public SettlementBatchVO getMerchant(long id) {
        long shopId = Long.parseLong(merchants.current().shopId());
        return required(repository.findByIdAndShop(id, shopId));
    }

    private PageResult<SettlementBatchVO> view(FinanceSettlementRepository.SettlementPage result,
            int page, int size) {
        return new PageResult<>(result.items().stream().map(this::view).toList(),
                page, size, result.total());
    }

    private SettlementBatchVO required(FinanceSettlementRepository.SettlementBatch batch) {
        if (batch == null) {
            throw FinanceBusinessException.notFound(
                    "SETTLEMENT_NOT_FOUND", "结算批次不存在");
        }
        return view(batch);
    }

    private SettlementBatchVO view(FinanceSettlementRepository.SettlementBatch batch) {
        return new SettlementBatchVO(Long.toString(batch.id()), Long.toString(batch.shopId()),
                batch.settlementDate(), batch.status(), batch.totalAmount(),
                batch.failureReason(), batch.processedTime());
    }
}
