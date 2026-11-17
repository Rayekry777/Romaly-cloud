package com.roamly.product.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.roamly.product.dto.BusinessDayHoursDTO;
import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductDetail;
import com.roamly.product.entity.VoucherProductTag;
import com.roamly.product.enums.BusinessMediaPurpose;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.enums.VoucherValidityType;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.product.result.PageResult;
import com.roamly.product.utils.converter.IdUtils;
import com.roamly.product.vo.AdminVoucherReviewDetailVO;
import com.roamly.product.vo.AdminVoucherReviewListItemVO;
import com.roamly.product.vo.BusinessMediaVO;
import com.roamly.product.vo.MerchantVoucherPackageItemVO;
import com.roamly.product.vo.MerchantVoucherProductVO;
import com.roamly.product.vo.ShopSummaryVO;
import com.roamly.product.vo.VoucherProductSectionVO;
import com.roamly.product.vo.VoucherProductTagVO;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.product.client.ProductMediaGateway;
import com.roamly.product.client.ProductShopGateway;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 只读组合product事实、merchant门店快照和platform媒体摘要。 */
@Service
public class AdminVoucherReviewQueryService {
    private static final TypeReference<List<Long>> IDS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<BusinessDayHoursDTO>> RULES_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<LocalDate>> DATES_TYPE = new TypeReference<>() {};

    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final ProductShopGateway shops;
    private final ProductMediaGateway media;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public AdminVoucherReviewQueryService(VoucherProductMapper products,
            VoucherPackageItemMapper items, VoucherProductDetailMapper details,
            VoucherProductTagMapper tags, ProductShopGateway shops, ProductMediaGateway media,
            JsonMapper json) {
        this(products, items, details, tags, shops, media, json, Clock.systemDefaultZone());
    }

    AdminVoucherReviewQueryService(VoucherProductMapper products,
            VoucherPackageItemMapper items, VoucherProductDetailMapper details,
            VoucherProductTagMapper tags, ProductShopGateway shops, ProductMediaGateway media,
            JsonMapper json, Clock clock) {
        this.products = products;
        this.items = items;
        this.details = details;
        this.tags = tags;
        this.shops = shops;
        this.media = media;
        this.json = json;
        this.clock = clock;
    }

    /** 按单体筛选与排序规则分页，并批量补齐门店和主账号摘要。 */
    public PageResult<AdminVoucherReviewListItemVO> list(
            VoucherReviewStatus status, VoucherProductType productType, String shopId,
            String keyword, int page, int size) {
        validatePage(page, size);
        Long parsedShop = StringUtils.hasText(shopId) ? IdUtils.parse(shopId, "shopId") : null;
        QueryWrapper<VoucherProduct> query = new QueryWrapper<VoucherProduct>()
                .eq(status != null, "review_status", status == null ? null : status.name())
                .eq(productType != null, "product_type", productType == null ? null : productType.name())
                .eq(parsedShop != null, "shop_id", parsedShop)
                .and(StringUtils.hasText(keyword), value -> value.like("title", keyword.trim())
                        .or().like("sub_title", keyword.trim()))
                .orderByDesc("submitted_at", "id");
        Page<VoucherProduct> result = products.selectPage(new Page<>(page, size), query);
        LinkedHashSet<Long> shopIds = result.getRecords().stream().map(VoucherProduct::getShopId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, ShopProductReviewSnapshot> snapshots = shops.reviewSnapshots(shopIds).stream()
                .collect(Collectors.toMap(ShopProductReviewSnapshot::id, Function.identity()));
        List<AdminVoucherReviewListItemVO> values = result.getRecords().stream()
                .map(product -> toListItem(product, snapshots.get(id(product.getShopId())))).toList();
        return new PageResult<>(values, page, size, result.getTotal());
    }

    /** 读取商品完整审核配置；门店缺失时仍保留product历史事实。 */
    public AdminVoucherReviewDetailVO get(Long productId) {
        VoucherProduct product = products.selectById(productId);
        if (product == null) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        ShopProductReviewSnapshot shop = shops.reviewSnapshots(List.of(product.getShopId())).stream()
                .findFirst().orElse(null);
        return new AdminVoucherReviewDetailVO(toProductView(product, shop), toShopSummary(shop),
                shop == null ? null : shop.merchantAccountId(), shop == null ? null : shop.merchantName());
    }

    private AdminVoucherReviewListItemVO toListItem(
            VoucherProduct product, ShopProductReviewSnapshot shop) {
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        VoucherReviewStatus review = VoucherReviewStatus.valueOf(product.getReviewStatus());
        VoucherSaleStatus sale = product.getSaleStatus() == null
                ? null : effectiveSaleStatus(product, shop, LocalDateTime.now(clock));
        return new AdminVoucherReviewListItemVO(id(product.getId()), id(product.getShopId()),
                shop == null ? null : shop.name(), shop == null ? null : shop.merchantAccountId(),
                shop == null ? null : shop.merchantName(), type, type.label(), product.getTitle(),
                product.getPriceAmount(), product.getMarketAmount(), review, review.label(), sale,
                sale == null ? null : sale.label(), product.getSubmittedAt(), product.getReviewedAt(),
                product.getVersion());
    }

    private MerchantVoucherProductVO toProductView(
            VoucherProduct product, ShopProductReviewSnapshot shop) {
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        VoucherReviewStatus review = VoucherReviewStatus.valueOf(product.getReviewStatus());
        VoucherSaleStatus sale = product.getSaleStatus() == null
                ? null : effectiveSaleStatus(product, shop, LocalDateTime.now(clock));
        VoucherValidityType validity = product.getValidityType() == null
                ? null : VoucherValidityType.valueOf(product.getValidityType());
        List<Long> detailIds = read(product.getDetailMediaIdsJson(), IDS_TYPE);
        VoucherMediaSnapshot mediaSnapshot = product.getCoverMediaId() == null && detailIds.isEmpty()
                ? new VoucherMediaSnapshot(null, List.of())
                : media.summaries(product.getId(), id(product.getCoverMediaId()),
                        detailIds.stream().map(String::valueOf).toList());
        List<MerchantVoucherPackageItemVO> itemValues = items.selectList(
                new QueryWrapper<VoucherPackageItem>().eq("product_id", product.getId())
                        .orderByAsc("sort_order", "id")).stream()
                .map(value -> new MerchantVoucherPackageItemVO(id(value.getId()), value.getName(),
                        value.getQuantity(), value.getUnit(), value.getUnitPriceAmount(), value.getSortOrder()))
                .toList();
        List<VoucherProductSectionVO> detailValues = details.selectList(
                new QueryWrapper<VoucherProductDetail>().eq("product_id", product.getId())
                        .orderByAsc("sort_order", "id")).stream()
                .map(value -> new VoucherProductSectionVO(id(value.getId()), value.getSectionType(),
                        value.getTitle(), value.getContent(), value.getSortOrder())).toList();
        List<VoucherProductTagVO> tagValues = tags.selectList(
                new QueryWrapper<VoucherProductTag>().eq("product_id", product.getId())
                        .orderByAsc("sort_order", "id")).stream()
                .map(value -> new VoucherProductTagVO(id(value.getId()), value.getText(),
                        value.getIconKey(), value.getColorToken(), value.getSortOrder())).toList();
        return new MerchantVoucherProductVO(id(product.getId()), id(product.getShopId()), type,
                type.label(), product.getTitle(), product.getSubTitle(), id(product.getCoverMediaId()),
                view(mediaSnapshot.cover()), detailIds.stream().map(String::valueOf).toList(),
                mediaSnapshot.details().stream().map(this::view).toList(), product.getPriceAmount(),
                product.getMarketAmount(), product.getMerchantSubsidyAmount(),
                product.getPlatformDiscountAmount(), product.getFaceValueAmount(),
                product.getMinimumSpendAmount(), product.getTotalUseCount(), product.getTotalStock(),
                product.getAvailableStock(), product.getSoldCount(), product.getPurchaseLimit(),
                product.getSaleBeginTime(), product.getSaleEndTime(), validity,
                validity == null ? null : validity.label(), product.getValidBeginTime(),
                product.getValidEndTime(), product.getValidDays(),
                read(product.getUsageRulesJson(), RULES_TYPE),
                read(product.getExcludedDatesJson(), DATES_TYPE), product.getReservationRequired(),
                product.getReservationNotice(), product.getStackable(), product.getRefundAnytime(),
                product.getRefundExpired(), itemValues, review, review.label(), sale,
                sale == null ? null : sale.label(), product.getRejectionReason(), product.getSubmittedAt(),
                product.getVersion(), product.getCreateTime(), product.getUpdateTime(), detailValues,
                tagValues, null, null, null);
    }

    static VoucherSaleStatus effectiveSaleStatus(VoucherProduct product,
            ShopProductReviewSnapshot shop, LocalDateTime now) {
        if (!VoucherReviewStatus.APPROVED.name().equals(product.getReviewStatus())
                || shop == null || !"ACTIVE".equals(shop.status())) return null;
        if (VoucherSaleStatus.OFF_SALE.name().equals(product.getSaleStatus())) {
            return VoucherSaleStatus.OFF_SALE;
        }
        if (product.getAvailableStock() == null || product.getAvailableStock() <= 0) {
            return VoucherSaleStatus.SOLD_OUT;
        }
        if (product.getSaleBeginTime() != null && now.isBefore(product.getSaleBeginTime())) {
            return VoucherSaleStatus.SCHEDULED;
        }
        if (product.getSaleEndTime() != null && now.isAfter(product.getSaleEndTime())) {
            return VoucherSaleStatus.ENDED;
        }
        return VoucherSaleStatus.ON_SALE;
    }

    private ShopSummaryVO toShopSummary(ShopProductReviewSnapshot shop) {
        return shop == null ? null : new ShopSummaryVO(
                shop.id(), shop.name(), shop.typeId(), shop.cover(), shop.address(), shop.score());
    }

    private BusinessMediaVO view(BusinessMediaSummary value) {
        if (value == null) return null;
        return new BusinessMediaVO(value.id(), BusinessMediaPurpose.valueOf(value.purpose()),
                value.purposeLabel(), value.originalFilename(), value.mimeType(), value.byteSize(),
                value.width(), value.height(), value.contentUrl(), value.expiresAt());
    }

    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.badRequest(
                    "INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        }
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return json.readValue(value == null || value.isBlank() ? "[]" : value, type);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("团购券结构化规则损坏", exception);
        }
    }

    private String id(Long value) { return value == null ? null : value.toString(); }
}
