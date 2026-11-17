package com.roamly.product.service.impl;

import com.roamly.product.dto.ProductDraftSnapshot;
import com.roamly.product.transaction.ProductSubmissionTransaction;
import com.roamly.product.transaction.ProductOffSaleTransaction;
import com.roamly.product.transaction.ProductDraftUpdateTransaction;
import com.roamly.product.transaction.ProductDraftTransaction;
import com.roamly.product.transaction.ProductDraftDeletionTransaction;
import com.roamly.product.transaction.ProductCopyTransaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.roamly.product.dto.BusinessDayHoursDTO;
import com.roamly.product.dto.MerchantVoucherProductCreateDTO;
import com.roamly.product.dto.MerchantVoucherProductOffSaleDTO;
import com.roamly.product.dto.MerchantVoucherProductSubmitDTO;
import com.roamly.product.dto.MerchantVoucherProductUpdateDTO;
import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductCashRule;
import com.roamly.product.entity.VoucherProductDetail;
import com.roamly.product.entity.VoucherProductDiscountRule;
import com.roamly.product.entity.VoucherProductMultiUseRule;
import com.roamly.product.entity.VoucherProductTag;
import com.roamly.product.enums.BusinessMediaPurpose;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.enums.VoucherValidityType;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.product.result.PageResult;
import com.roamly.product.service.MerchantVoucherProductService;
import com.roamly.product.vo.BusinessMediaVO;
import com.roamly.product.vo.MerchantVoucherPackageItemVO;
import com.roamly.product.vo.MerchantVoucherProductVO;
import com.roamly.product.vo.VoucherProductCashRuleVO;
import com.roamly.product.vo.VoucherProductDiscountRuleVO;
import com.roamly.product.vo.VoucherProductMultiUseRuleVO;
import com.roamly.product.vo.VoucherProductSectionVO;
import com.roamly.product.vo.VoucherProductTagVO;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.product.client.ProductMediaGateway;
import com.roamly.product.repository.ProductMediaChangeStore;
import com.roamly.product.repository.ProductDeletionRecoveryStore;
import com.roamly.product.security.ProductMerchantAuthorityService;
import com.roamly.product.client.ProductTradeGateway;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 通过merchant权威会话隔离门店，编排商品写入并组合product与platform展示事实。 */
@Slf4j
@Service
public class MerchantVoucherProductServiceImpl implements MerchantVoucherProductService {
    private static final TypeReference<List<Long>> IDS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<BusinessDayHoursDTO>> RULES_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<LocalDate>> DATES_TYPE = new TypeReference<>() {};

    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final VoucherProductCashRuleMapper cashRules;
    private final VoucherProductDiscountRuleMapper discountRules;
    private final VoucherProductMultiUseRuleMapper multiUseRules;
    private final ProductMerchantAuthorityService authorities;
    private final ProductMediaGateway media;
    private final ProductDraftTransaction draftTransaction;
    private final ProductDraftUpdateTransaction draftUpdateTransaction;
    private final ProductSubmissionTransaction submissionTransaction;
    private final ProductOffSaleTransaction offSaleTransaction;
    private final ProductDraftDeletionTransaction deletionTransaction;
    private final ProductCopyTransaction copyTransaction;
    private final ProductDraftValidator draftValidator;
    private final ProductMediaChangeStore mediaChanges;
    private final ProductDeletionRecoveryStore deletionRecoveries;
    private final ProductTradeGateway trade;
    private final JsonMapper json;

    public MerchantVoucherProductServiceImpl(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductMerchantAuthorityService authorities,
            ProductMediaGateway media, ProductDraftTransaction draftTransaction,
            ProductDraftUpdateTransaction draftUpdateTransaction, ProductSubmissionTransaction submissionTransaction,
            ProductOffSaleTransaction offSaleTransaction, ProductDraftDeletionTransaction deletionTransaction,
            ProductCopyTransaction copyTransaction,
            ProductDraftValidator draftValidator, ProductMediaChangeStore mediaChanges,
            ProductDeletionRecoveryStore deletionRecoveries, ProductTradeGateway trade, JsonMapper json) {
        this.products = products;
        this.items = items;
        this.details = details;
        this.tags = tags;
        this.cashRules = cashRules;
        this.discountRules = discountRules;
        this.multiUseRules = multiUseRules;
        this.authorities = authorities;
        this.media = media;
        this.draftTransaction = draftTransaction;
        this.draftUpdateTransaction = draftUpdateTransaction;
        this.submissionTransaction = submissionTransaction;
        this.offSaleTransaction = offSaleTransaction;
        this.deletionTransaction = deletionTransaction;
        this.copyTransaction = copyTransaction;
        this.draftValidator = draftValidator;
        this.mediaChanges = mediaChanges;
        this.deletionRecoveries = deletionRecoveries;
        this.trade = trade;
        this.json = json;
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO create(MerchantVoucherProductCreateDTO request) {
        MerchantAuthority authority = requireVoucherManager();
        Long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        VoucherProduct product = draftTransaction.create(authority, shopId,
                request.productType(), authorities.requestId());
        log.info("[商户建券] 空草稿创建成功，merchantAccountId={}，productId={}，type={}",
                authority.id(), product.getId(), request.productType());
        return toView(product);
    }

    /** {@inheritDoc} */
    @Override
    public PageResult<MerchantVoucherProductVO> list(
            String reviewStatus, String productType, String keyword, int page, int size) {
        Long shopId = requireVoucherManagerShop();
        validatePage(page, size);
        VoucherReviewStatus review = parseOptional(reviewStatus, VoucherReviewStatus.class, "审核状态无效");
        VoucherProductType type = parseOptional(productType, VoucherProductType.class, "券型无效");
        QueryWrapper<VoucherProduct> query = new QueryWrapper<VoucherProduct>()
                .eq("shop_id", shopId).orderByDesc("update_time").orderByDesc("id");
        if (review != null) query.eq("review_status", review.name());
        if (type != null) query.eq("product_type", type.name());
        if (StringUtils.hasText(keyword)) {
            String normalized = keyword.trim();
            if (normalized.length() > 120) {
                throw BusinessException.badRequest("INVALID_ARGUMENT", "关键词不能超过120个字符");
            }
            query.like("title", normalized);
        }
        Page<VoucherProduct> result = products.selectPage(new Page<>(page, size), query);
        return new PageResult<>(result.getRecords().stream().map(this::toView).toList(),
                page, size, result.getTotal());
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO get(Long productId) {
        Long shopId = requireVoucherManagerShop();
        VoucherProduct product = products.selectById(productId);
        if (product == null || !shopId.equals(product.getShopId())) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        return toView(product);
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO update(Long productId, MerchantVoucherProductUpdateDTO request) {
        MerchantAuthority authority = requireVoucherManager();
        long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        VoucherProduct current = products.selectById(productId);
        if (current == null || !Long.valueOf(shopId).equals(current.getShopId())) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        String fingerprint = fingerprint(request);
        var existing = mediaChanges.find(productId, request.version());
        if (existing.isPresent()) {
            return recoverExisting(authority, current, request.version(), fingerprint, existing.get());
        }
        VoucherReviewStatus status = VoucherReviewStatus.valueOf(current.getReviewStatus());
        if (status != VoucherReviewStatus.DRAFT && status != VoucherReviewStatus.REJECTED) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_NOT_EDITABLE", "团购券当前不可编辑");
        }
        if (!current.getVersion().equals(request.version())) throw versionConflict();

        ProductDraftSnapshot snapshot = draftValidator.validate(current, request);
        String operationId = "voucher-update-" + productId + "-" + request.version() + "-"
                + fingerprint.substring(0, 24);
        media.prepare(operationId, authority.id(), productId, id(snapshot.coverMediaId()),
                snapshot.detailMediaIds().stream().map(String::valueOf).toList());
        try {
            draftUpdateTransaction.update(authority, shopId, productId, request.version(), snapshot,
                    fingerprint, operationId, authorities.requestId());
        } catch (RuntimeException failure) {
            var committedByPeer = mediaChanges.find(productId, request.version());
            if (committedByPeer.isPresent() && matches(authority, fingerprint, committedByPeer.get())) {
                VoucherProduct latest = products.selectById(productId);
                return recoverExisting(authority, latest, request.version(), fingerprint, committedByPeer.get());
            }
            try {
                media.rollback(operationId, productId);
            } catch (RuntimeException rollbackFailure) {
                log.warn("[商户建券] 本地保存失败且媒体回滚待补偿，productId={}，operationId={}",
                        productId, operationId);
            }
            throw failure;
        }
        ensureMediaCommitted(operationId, productId);
        mediaChanges.markCommitted(productId, request.version());
        VoucherProduct updated = products.selectById(productId);
        log.info("[商户建券] 草稿保存成功，merchantAccountId={}，productId={}，version={}",
                authority.id(), productId, updated.getVersion());
        return toView(updated);
    }

    /** {@inheritDoc} */
    @Override
    public void delete(Long productId) {
        MerchantAuthority authority = requireVoucherManager();
        long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        var recovery = deletionRecoveries.find(productId);
        if (recovery.isPresent()) {
            ProductDeletionRecoveryStore.RecoveryRecord record = recovery.get();
            if (!record.payload().shopId().equals(Long.toString(shopId))
                    || !record.payload().merchantAccountId().equals(authority.id())
                    || !record.fingerprint().equals(deleteFingerprint(productId, shopId, authority.id()))) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
            }
            ensureDeleteMediaCommitted(record.payload().operationId(), productId);
            deletionRecoveries.remove(productId);
            log.info("[商户建券] 草稿删除恢复完成，merchantAccountId={}，productId={}", authority.id(), productId);
            return;
        }
        VoucherProduct current = products.selectById(productId);
        if (current == null || !Long.valueOf(shopId).equals(current.getShopId())) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        if (!VoucherReviewStatus.DRAFT.name().equals(current.getReviewStatus())
                || current.getSubmittedAt() != null) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "只有从未提交的草稿可以删除");
        }
        if (trade.hasOrders(productId)) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_HAS_ORDERS", "团购券已有订单不可删除");
        }
        String operationId = "voucher-delete-" + productId;
        media.prepare(operationId, authority.id(), productId, null, List.of());
        try {
            deletionTransaction.delete(authority, shopId, productId, operationId, authorities.requestId());
        } catch (RuntimeException failure) {
            try {
                media.rollback(operationId, productId);
            } catch (RuntimeException rollbackFailure) {
                log.warn("[商户建券] 草稿删除失败且媒体回滚待补偿，productId={}，operationId={}",
                        productId, operationId);
            }
            throw failure;
        }
        ensureDeleteMediaCommitted(operationId, productId);
        deletionRecoveries.remove(productId);
        log.info("[商户建券] 草稿删除成功，merchantAccountId={}，productId={}", authority.id(), productId);
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO copy(Long productId) {
        MerchantAuthority authority = requireVoucherManager();
        long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        VoucherProduct source = products.selectById(productId);
        if (source == null || !Long.valueOf(shopId).equals(source.getShopId())) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        long targetId = DefaultIdentifierGenerator.getInstance().nextId(source).longValue();
        String operationId = "voucher-copy-" + targetId;
        List<Long> sourceDetails = read(source.getDetailMediaIdsJson(), IDS_TYPE);
        var prepared = media.copy(operationId, authority.id(), productId, targetId,
                id(source.getCoverMediaId()), sourceDetails.stream().map(String::valueOf).toList());
        Long copiedCover = prepared.cover() == null ? null : parsePositiveId(prepared.cover().id(), "platform返回了非法媒体ID");
        List<Long> copiedDetails = prepared.details().stream()
                .map(value -> parsePositiveId(value.id(), "platform返回了非法媒体ID")).toList();
        VoucherProduct target;
        try {
            target = copyTransaction.copy(authority, shopId, productId, source.getVersion(), targetId,
                    copiedCover, copiedDetails, authorities.requestId());
        } catch (RuntimeException failure) {
            try {
                media.rollback(operationId, targetId);
            } catch (RuntimeException rollbackFailure) {
                log.warn("[商户建券] 商品复制失败且媒体回滚待补偿，sourceProductId={}，targetProductId={}",
                        productId, targetId);
            }
            throw failure;
        }
        ensureMediaCommitted(operationId, targetId);
        log.info("[商户建券] 商品复制成功，merchantAccountId={}，sourceProductId={}，targetProductId={}",
                authority.id(), productId, targetId);
        return toView(target);
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO submit(
            Long productId, String idempotencyKey, MerchantVoucherProductSubmitDTO request) {
        MerchantAuthority authority = requireVoucherManager();
        long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        VoucherProduct submitted = submissionTransaction.submit(authority, shopId, productId,
                request.version(), idempotencyKey, authorities.requestId());
        log.info("[商户建券] 团购券提交审核成功，merchantAccountId={}，productId={}，version={}",
                authority.id(), productId, submitted.getVersion());
        return toView(submitted);
    }

    /** {@inheritDoc} */
    @Override
    public MerchantVoucherProductVO offSale(
            Long productId, String idempotencyKey, MerchantVoucherProductOffSaleDTO request) {
        MerchantAuthority authority = requireVoucherManager();
        long shopId = parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        VoucherProduct product = offSaleTransaction.offSale(authority, shopId, productId,
                request.version(), idempotencyKey, request.reason(), authorities.requestId());
        log.info("[商户建券] 团购券下架成功，merchantAccountId={}，productId={}，version={}",
                authority.id(), productId, product.getVersion());
        return toView(product);
    }

    private MerchantVoucherProductVO recoverExisting(MerchantAuthority authority, VoucherProduct current,
            Integer sourceVersion, String fingerprint, ProductMediaChangeStore.RecoveryRecord recovery) {
        if (recovery.completed() || current == null || !matches(authority, fingerprint, recovery)
                || !Integer.valueOf(sourceVersion + 1).equals(current.getVersion())) {
            throw versionConflict();
        }
        ensureMediaCommitted(recovery.payload().operationId(), current.getId());
        mediaChanges.markCommitted(current.getId(), sourceVersion);
        return toView(current);
    }

    private boolean matches(MerchantAuthority authority, String fingerprint,
            ProductMediaChangeStore.RecoveryRecord recovery) {
        return fingerprint.equals(recovery.fingerprint())
                && authority.id().equals(recovery.payload().merchantAccountId());
    }

    private void ensureMediaCommitted(String operationId, Long productId) {
        try {
            var result = media.commit(operationId, productId);
            if (!"COMMITTED".equals(result.state())) throw mediaRecoveryRequired();
        } catch (BusinessException firstFailure) {
            try {
                var state = media.bindingSnapshot(operationId, productId);
                if ("COMMITTED".equals(state.state())) return;
                if ("PREPARED".equals(state.state())
                        && "COMMITTED".equals(media.commit(operationId, productId).state())) return;
            } catch (RuntimeException recoveryFailure) {
                log.warn("[商户建券] 媒体提交结果待恢复，productId={}，operationId={}", productId, operationId);
            }
            throw mediaRecoveryRequired();
        }
    }

    private void ensureDeleteMediaCommitted(String operationId, Long productId) {
        try {
            if ("COMMITTED".equals(media.commit(operationId, productId).state())) return;
        } catch (BusinessException firstFailure) {
            try {
                var state = media.bindingSnapshot(operationId, productId);
                if ("COMMITTED".equals(state.state())) return;
                if ("PREPARED".equals(state.state())
                        && "COMMITTED".equals(media.commit(operationId, productId).state())) return;
            } catch (RuntimeException recoveryFailure) {
                log.warn("[商户建券] 删除后的媒体清理待恢复，productId={}，operationId={}",
                        productId, operationId);
            }
            throw mediaRecoveryRequired();
        }
        throw mediaRecoveryRequired();
    }

    private String deleteFingerprint(Long productId, long shopId, String merchantAccountId) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (productId + ":" + shopId + ":" + merchantAccountId)
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持SHA-256", exception);
        }
    }

    private String fingerprint(MerchantVoucherProductUpdateDTO request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(
                    json.writeValueAsString(request).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持SHA-256", exception);
        }
    }

    private BusinessException versionConflict() {
        return new BusinessException(409, "VOUCHER_PRODUCT_VERSION_CONFLICT", "团购券版本已变化，请重新加载");
    }

    private BusinessException mediaRecoveryRequired() {
        return new BusinessException(503, "PRODUCT_MEDIA_RECOVERY_REQUIRED", "商品已保存，媒体状态正在恢复，请稍后重试");
    }

    private MerchantVoucherProductVO toView(VoucherProduct product) {
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        VoucherReviewStatus review = VoucherReviewStatus.valueOf(product.getReviewStatus());
        VoucherSaleStatus sale = product.getSaleStatus() == null
                ? null : VoucherSaleStatus.valueOf(product.getSaleStatus());
        VoucherValidityType validity = product.getValidityType() == null
                ? null : VoucherValidityType.valueOf(product.getValidityType());
        List<Long> detailMediaIds = read(product.getDetailMediaIdsJson(), IDS_TYPE);
        VoucherMediaSnapshot mediaSnapshot = product.getCoverMediaId() == null && detailMediaIds.isEmpty()
                ? new VoucherMediaSnapshot(null, List.of())
                : media.summaries(product.getId(), id(product.getCoverMediaId()),
                        detailMediaIds.stream().map(String::valueOf).toList());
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
                .map(value -> new VoucherProductTagVO(id(value.getId()), value.getText(), value.getIconKey(),
                        value.getColorToken(), value.getSortOrder())).toList();
        VoucherProductCashRule cash = cashRules.selectById(product.getId());
        VoucherProductDiscountRule discount = discountRules.selectById(product.getId());
        VoucherProductMultiUseRule multi = multiUseRules.selectById(product.getId());
        return new MerchantVoucherProductVO(
                id(product.getId()), id(product.getShopId()), type, type.label(), product.getTitle(),
                product.getSubTitle(), id(product.getCoverMediaId()), view(mediaSnapshot.cover()),
                detailMediaIds.stream().map(String::valueOf).toList(),
                mediaSnapshot.details().stream().map(this::view).toList(),
                product.getPriceAmount(), product.getMarketAmount(), product.getMerchantSubsidyAmount(),
                product.getPlatformDiscountAmount(), product.getFaceValueAmount(),
                product.getMinimumSpendAmount(), product.getTotalUseCount(), product.getTotalStock(),
                product.getAvailableStock(), product.getSoldCount(), product.getPurchaseLimit(),
                product.getSaleBeginTime(), product.getSaleEndTime(), validity,
                validity == null ? null : validity.label(), product.getValidBeginTime(),
                product.getValidEndTime(), product.getValidDays(), read(product.getUsageRulesJson(), RULES_TYPE),
                read(product.getExcludedDatesJson(), DATES_TYPE), product.getReservationRequired(),
                product.getReservationNotice(), product.getStackable(), product.getRefundAnytime(),
                product.getRefundExpired(), itemValues, review, review.label(), sale,
                sale == null ? null : sale.label(), product.getRejectionReason(), product.getSubmittedAt(),
                product.getVersion(), product.getCreateTime(), product.getUpdateTime(), detailValues, tagValues,
                cash == null ? null : new VoucherProductCashRuleVO(cash.getFaceValueAmount(),
                        cash.getMinimumSpendAmount(), cash.getDescription()),
                discount == null ? null : new VoucherProductDiscountRuleVO(discount.getDiscountText(),
                        discount.getApplicableScope(), discount.getUsagePeriodText(), discount.getDescription()),
                multi == null ? null : new VoucherProductMultiUseRuleVO(multi.getTotalUseCount(),
                        multi.getUseUnit(), multi.getDescription()));
    }

    private Long requireVoucherManagerShop() {
        return parsePositiveId(requireVoucherManager().shopId(), "merchant返回了非法门店ID");
    }

    private MerchantAuthority requireVoucherManager() {
        MerchantAuthority authority = authorities.current();
        if (!"ACTIVE".equals(authority.status()) || authority.shopId() == null) {
            throw new BusinessException(403, "MERCHANT_ACTIVATION_REQUIRED", "商户账号尚未激活");
        }
        if (!"TENANT".equals(authority.role()) && !"MANAGER".equals(authority.role())) {
            throw new BusinessException(403, "MERCHANT_FORBIDDEN", "当前角色无权管理团购券");
        }
        parsePositiveId(authority.id(), "merchant返回了非法账号ID");
        parsePositiveId(authority.shopId(), "merchant返回了非法门店ID");
        return authority;
    }

    private Long parsePositiveId(String value, String message) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalStateException(message, exception);
        }
    }

    private BusinessMediaVO view(BusinessMediaSummary value) {
        if (value == null) return null;
        return new BusinessMediaVO(value.id(), BusinessMediaPurpose.valueOf(value.purpose()),
                value.purposeLabel(), value.originalFilename(), value.mimeType(), value.byteSize(),
                value.width(), value.height(), value.contentUrl(), value.expiresAt());
    }

    private <E extends Enum<E>> E parseOptional(String value, Class<E> type, String message) {
        if (!StringUtils.hasText(value)) return null;
        try { return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", message);
        }
    }

    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.badRequest("INVALID_PAGE", "page必须大于等于1，size必须在1至100之间");
        }
    }

    private <T> T read(String value, TypeReference<T> type) {
        try { return json.readValue(value == null || value.isBlank() ? "[]" : value, type); }
        catch (RuntimeException exception) {
            throw new IllegalStateException("团购券结构化字段损坏", exception);
        }
    }

    private String id(Long value) { return value == null ? null : value.toString(); }
}
