package com.roamly.trade;

import com.ray.exception.BusinessException;
import com.ray.result.PageResult;
import com.ray.vo.VoucherOrderVO;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 实时校验交易只读权限并保持单体管理端订单列表的筛选语义。 */
@Service
public class AdminOrderQueryService {
    private static final Set<String> STATUSES = Set.of("PENDING_PAYMENT", "PAID", "CANCELED",
            "COMPLETED", "REFUNDING", "REFUNDED");
    private final TradeAdminAuthorityService authority;
    private final AdminOrderQueryRepository repository;

    public AdminOrderQueryService(TradeAdminAuthorityService authority, AdminOrderQueryRepository repository) {
        this.authority = authority;
        this.repository = repository;
    }

    /** 权限先于业务参数解析；空白状态不筛选，历史退款状态继续可查。 */
    public PageResult<VoucherOrderVO> list(String status, int page, int size) {
        authority.current();
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        }
        String normalized = status == null || status.isBlank() ? null
                : status.trim().toUpperCase(Locale.ROOT);
        if (normalized != null && !STATUSES.contains(normalized)) {
            throw BusinessException.badRequest("INVALID_STATUS", "订单状态无效");
        }
        return repository.list(normalized, page, size);
    }
}
