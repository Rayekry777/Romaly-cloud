package com.roamly.finance;

import com.ray.result.PageResult;
import com.ray.vo.SettlementBatchVO;
import org.springframework.stereotype.Service;

/** 管理端和商户端结算批次只读查询。 */
@Service
public class FinanceSettlementService {
    static final String PERMISSION = "SETTLEMENT_MANAGE";
    private final FinanceAdminAuthorityService admins;
    private final FinanceMerchantAuthorityService merchants;
    private final FinanceSettlementRepository repository;

    public FinanceSettlementService(FinanceAdminAuthorityService admins,
            FinanceMerchantAuthorityService merchants,
            FinanceSettlementRepository repository) {
        this.admins = admins;
        this.merchants = merchants;
        this.repository = repository;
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
