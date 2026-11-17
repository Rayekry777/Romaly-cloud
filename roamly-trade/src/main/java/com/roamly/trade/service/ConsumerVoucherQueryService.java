package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerVoucherQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.ShopSummaryVO;
import com.roamly.trade.vo.UserVoucherVO;
import com.roamly.api.product.ProductOrderSummary;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 券包保留单体惰性过期顺序，展示依赖在本地更新提交后读取。 */
@Service
public class ConsumerVoucherQueryService {
    private static final Set<String> STATUSES = Set.of("UNUSED", "PARTIALLY_USED", "USED", "EXPIRED", "REFUNDING", "REFUNDED");
    private final TradeAuthorityGateway gateway;
    private final ConsumerVoucherQueryRepository repository;
    public ConsumerVoucherQueryService(TradeAuthorityGateway gateway, ConsumerVoucherQueryRepository repository) {
        this.gateway = gateway; this.repository = repository;
    }

    /** 分页非法不刷新；状态非法仍保留已提交的本人惰性过期，与单体一致。 */
    public PageResult<UserVoucherVO> list(String status, int page, int size) {
        Long userId = Long.valueOf(gateway.requireConsumer().id());
        if (page < 1 || size < 1 || size > 100) throw BusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        repository.expire(userId);
        String state = status == null || status.isBlank() ? null : status.toUpperCase(Locale.ROOT);
        if (state != null && !STATUSES.contains(state)) throw BusinessException.badRequest("INVALID_STATUS", "用户券状态无效");
        var result = repository.list(userId, state, page, size);
        var views = new Presentation();
        return new PageResult<>(result.items().stream().map(views::view).toList(), page, size, result.total());
    }

    /** 先刷新本人券，再以ID和本人归属查询；不存在与他人券保持相同404。 */
    public UserVoucherVO get(Long id) {
        Long userId = Long.valueOf(gateway.requireConsumer().id());
        repository.expire(userId);
        var voucher = repository.find(id, userId);
        if (voucher == null) throw BusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在");
        return new Presentation().view(voucher);
    }

    /** 缓存仅存活于本次请求，包含明确缺失结果，避免分页重复查询同一所有者。 */
    private class Presentation {
        private final Map<String, ProductOrderSummary> products = new HashMap<>();
        private final Map<String, ShopSummaryVO> shops = new HashMap<>();
        private UserVoucherVO view(ConsumerVoucherQueryRepository.VoucherRow row) {
            ShopSummaryVO shop = null;
            if (row.shopId() != null) {
                if (!shops.containsKey(row.shopId())) {
                    var item = gateway.orderShop(Long.valueOf(row.shopId()));
                    shops.put(row.shopId(), item == null ? null : new ShopSummaryVO(item.id(), item.name(), item.typeId(),
                            item.cover(), item.address(), item.score()));
                }
                shop = shops.get(row.shopId());
            }
            ProductOrderSummary product = null;
            if (row.productId() != null) {
                if (!products.containsKey(row.productId())) products.put(row.productId(), gateway.orderProduct(Long.valueOf(row.productId())));
                product = products.get(row.productId());
            }
            return new UserVoucherVO(row.id(), row.voucherCode(), row.orderId(), row.productId(),
                    product == null ? null : product.title(), shop, row.status(), row.validFrom(), row.expireTime(),
                    row.usedTime(), product == null ? null : product.usageRules());
        }
    }
}
