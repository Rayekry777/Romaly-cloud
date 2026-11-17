package com.roamly.product.transaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product本地短事务内更新平台补贴并追加管理员审计Outbox。 */
@Service
public class ProductPlatformSubsidyTransaction {
    private final VoucherProductMapper products;
    private final ProductAuditEventStore audits;

    public ProductPlatformSubsidyTransaction(VoucherProductMapper products, ProductAuditEventStore audits) {
        this.products = products;
        this.audits = audits;
    }

    /** 按精确版本更新补贴；平台与商家补贴之和不能超过当前售价。 */
    @Transactional
    public void update(AdminAuthority authority, long productId, int version, long amount, String traceId) {
        VoucherProduct product = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).last("FOR UPDATE"));
        if (product == null) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        if (!Integer.valueOf(version).equals(product.getVersion())) {
            throw versionConflict();
        }
        long merchantAmount = product.getMerchantSubsidyAmount() == null
                ? 0 : product.getMerchantSubsidyAmount();
        if (amount < 0 || amount > 100000000 || product.getPriceAmount() == null
                || merchantAmount + amount > product.getPriceAmount()) {
            throw BusinessException.badRequest(
                    "INVALID_SUBSIDY_AMOUNT", "商家补贴与平台补贴合计不能超过售价，请先填写售价");
        }
        long previous = product.getPlatformDiscountAmount() == null
                ? 0 : product.getPlatformDiscountAmount();
        int affected = products.update(null, new UpdateWrapper<VoucherProduct>()
                .eq("id", productId).eq("version", version)
                .set("platform_discount_amount", amount).setSql("version=version+1"));
        if (affected != 1) {
            throw versionConflict();
        }
        product.setPlatformDiscountAmount(amount).setVersion(version + 1);
        audits.appendPlatformSubsidyUpdated(authority, product, traceId, previous, amount);
    }

    private BusinessException versionConflict() {
        return new BusinessException(409, "VOUCHER_REVIEW_VERSION_CONFLICT", "商品已变化，请刷新后重新设置");
    }
}
