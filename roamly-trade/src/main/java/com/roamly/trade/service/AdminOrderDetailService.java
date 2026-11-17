package com.roamly.trade.service;

import com.roamly.trade.repository.AdminOrderQueryRepository;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.ShopSummaryVO;
import com.roamly.trade.vo.VoucherOrderDetailVO;
import com.roamly.trade.vo.VoucherProductVO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;

/** 保留订单历史快照，并在短数据库查询之外读取商品和门店当前展示摘要。 */
@Service
public class AdminOrderDetailService {
    private final TradeAdminAuthorityService authority;
    private final AdminOrderQueryRepository repository;
    private final TradeAuthorityGateway gateway;
    private final Clock clock;

    public AdminOrderDetailService(TradeAdminAuthorityService authority, AdminOrderQueryRepository repository,
            TradeAuthorityGateway gateway, Clock clock) {
        this.authority = authority;
        this.repository = repository;
        this.gateway = gateway;
        this.clock = clock;
    }

    /** 权限失败不读订单；记录缺失不访问摘要服务，依赖故障不返回伪造成功。 */
    public VoucherOrderDetailVO get(Long orderId) {
        authority.current();
        var order = repository.find(orderId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        var product = order.productId() == null ? null : gateway.orderProduct(Long.valueOf(order.productId()));
        var shop = order.shopId() == null ? null : gateway.orderShop(Long.valueOf(order.shopId()));
        VoucherProductVO productView = product == null ? null : new VoucherProductVO(product.id(),
                product.shopId(), product.title(), product.subtitle(), null, product.payAmount(),
                product.originalAmount(), product.stock(), product.soldCount(), product.perUserLimit(),
                product.productType(), product.status(), product.saleStartTime(), product.saleEndTime(), null, null);
        ShopSummaryVO shopView = shop == null ? null : new ShopSummaryVO(shop.id(), shop.name(),
                shop.typeId(), shop.cover(), shop.address(), shop.score());
        return new VoucherOrderDetailVO(order, productView, shopView, LocalDateTime.now(clock),
                order.expireTime(), null, List.of());
    }
}
