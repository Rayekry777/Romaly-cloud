package com.roamly.product.service.impl;

import com.roamly.product.dto.ProductDraftSnapshot;

import com.roamly.product.dto.BusinessDayHoursDTO;
import com.roamly.product.dto.BusinessPeriodDTO;
import com.roamly.product.dto.MerchantVoucherPackageItemDTO;
import com.roamly.product.dto.MerchantVoucherProductUpdateDTO;
import com.roamly.product.dto.VoucherProductCashRuleDTO;
import com.roamly.product.dto.VoucherProductDetailDTO;
import com.roamly.product.dto.VoucherProductDiscountRuleDTO;
import com.roamly.product.dto.VoucherProductMultiUseRuleDTO;
import com.roamly.product.dto.VoucherProductTagDTO;
import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.BusinessDayOfWeek;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherValidityType;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.utils.converter.IdUtils;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 保持单体规则不变，校验并归一化商品草稿完整快照。 */
@Component
public class ProductDraftValidator {
    private static final TypeReference<List<BusinessDayHoursDTO>> RULES_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<LocalDate>> DATES_TYPE = new TypeReference<>() {};
    private static final Set<String> ICON_KEYS = Set.of(
            "shop", "coupon", "star", "file", "scan", "refresh", "info", "location");
    private final JsonMapper json;

    public ProductDraftValidator(JsonMapper json) {
        this.json = json;
    }

    ProductDraftSnapshot validate(VoucherProduct product, MerchantVoucherProductUpdateDTO request) {
        Long coverMediaId = request.coverMediaId() == null
                ? null : IdUtils.parse(request.coverMediaId(), "coverMediaId");
        List<Long> detailMediaIds = parseIds(request.detailMediaIds());
        if (coverMediaId != null && detailMediaIds.contains(coverMediaId)) {
            throw incomplete("封面不能同时作为详情图片");
        }
        VoucherValidityType validity = parseOptional(request.validityType());
        List<BusinessDayHoursDTO> usageRules = normalizeRules(request.usageRules());
        List<LocalDate> excludedDates = distinctDates(request.excludedDates());
        List<MerchantVoucherPackageItemDTO> packageItems = normalizeItems(request.packageItems());
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        if (type != VoucherProductType.CASH && request.cashRule() != null) {
            throw typeConflict("仅代金券可以填写 cashRule");
        }
        if (type != VoucherProductType.DISCOUNT && request.discountRule() != null) {
            throw typeConflict("仅折扣券可以填写 discountRule");
        }
        if (type != VoucherProductType.MULTI_USE && request.multiUseRule() != null) {
            throw typeConflict("仅次卡可以填写 multiUseRule");
        }
        ProductDraftSnapshot snapshot = new ProductDraftSnapshot(
                normalize(request.title()), normalize(request.subTitle()), coverMediaId, detailMediaIds,
                request.priceAmount(), request.marketAmount(),
                request.merchantSubsidyAmount() == null ? 0L : request.merchantSubsidyAmount(),
                product.getPlatformDiscountAmount() == null ? 0L : product.getPlatformDiscountAmount(),
                request.faceValueAmount(), request.minimumSpendAmount(), request.totalUseCount(),
                request.totalStock(), request.purchaseLimit(), request.saleBeginTime(), request.saleEndTime(),
                validity, request.validBeginTime(), request.validEndTime(), request.validDays(), usageRules,
                excludedDates, request.reservationRequired(), normalize(request.reservationNotice()),
                request.stackable(), request.refundAnytime(), request.refundExpired(), packageItems,
                normalizeDetails(request.details()), normalizeTags(request.tags()),
                normalize(request.cashRule()), normalize(request.discountRule()), normalize(request.multiUseRule()));
        validateDraft(type, snapshot);
        return snapshot;
    }

    /** 按单体提交规则校验已持久化的完整商品事实。 */
    public void validateComplete(VoucherProduct product, List<VoucherPackageItem> items) {
        if (!StringUtils.hasText(product.getTitle())) throw incomplete("请填写团购券标题");
        if (product.getCoverMediaId() == null) throw incomplete("请上传一张团购券封面");
        if (product.getPriceAmount() == null || product.getPriceAmount() < 1
                || product.getPriceAmount() > 100000000) {
            throw incomplete("售价必须在1至100000000分之间");
        }
        if (product.getMarketAmount() == null || product.getMarketAmount() < product.getPriceAmount()) {
            throw incomplete("门市价不得低于售价");
        }
        if (product.getTotalStock() == null || product.getTotalStock() < 1
                || product.getTotalStock() > 1000000) {
            throw incomplete("总库存必须在1至1000000之间");
        }
        if (product.getPurchaseLimit() == null || product.getPurchaseLimit() < 1
                || product.getPurchaseLimit() > 100 || product.getPurchaseLimit() > product.getTotalStock()) {
            throw incomplete("限购必须在1至100之间且不能大于总库存");
        }
        if (product.getSoldCount() == null || product.getSoldCount() != 0) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "已有销量的商品不能作为草稿提交");
        }
        if (product.getSaleBeginTime() == null || product.getSaleEndTime() == null
                || !product.getSaleBeginTime().isBefore(product.getSaleEndTime())) {
            throw incomplete("请填写有效的销售开始和结束时间");
        }
        VoucherValidityType validity = requiredValidity(product.getValidityType());
        if (validity == VoucherValidityType.FIXED_RANGE) {
            if (product.getValidBeginTime() == null || product.getValidEndTime() == null
                    || !product.getValidBeginTime().isBefore(product.getValidEndTime())
                    || !product.getValidEndTime().isAfter(product.getSaleBeginTime())) {
                throw incomplete("请填写有效且晚于开售时间的固定有效期");
            }
        } else if (product.getValidDays() == null || product.getValidDays() < 1
                || product.getValidDays() > 365) {
            throw incomplete("购买后有效天数必须在1至365之间");
        }
        List<BusinessDayHoursDTO> rules = read(product.getUsageRulesJson(), RULES_TYPE);
        validateCompleteRules(rules);
        List<LocalDate> excluded = read(product.getExcludedDatesJson(), DATES_TYPE);
        if (validity == VoucherValidityType.FIXED_RANGE) {
            LocalDate begin = product.getValidBeginTime().toLocalDate();
            LocalDate end = product.getValidEndTime().toLocalDate();
            if (excluded.stream().anyMatch(value -> value.isBefore(begin) || value.isAfter(end))) {
                throw incomplete("不可用日期必须落在固定有效期内");
            }
        }
        if (Boolean.TRUE.equals(product.getReservationRequired())
                && !StringUtils.hasText(product.getReservationNotice())) {
            throw incomplete("需要预约时必须填写预约说明");
        }
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        switch (type) {
            case PACKAGE -> {
                if (items.isEmpty() || items.size() > 50) throw incomplete("套餐券必须包含1至50条明细");
            }
            case CASH -> {
                if (product.getFaceValueAmount() == null || product.getFaceValueAmount() <= 0) {
                    throw incomplete("代金券抵扣额必须大于0");
                }
                if (product.getPriceAmount() > product.getFaceValueAmount()) {
                    throw incomplete("代金券售价不能高于抵扣额");
                }
                if (product.getMinimumSpendAmount() == null
                        || product.getMinimumSpendAmount() < product.getFaceValueAmount()) {
                    throw incomplete("代金券最低消费不能低于抵扣额");
                }
                if (!items.isEmpty()) throw typeConflict("代金券不能包含套餐明细");
            }
            case DISCOUNT -> {
                if (product.getFaceValueAmount() != null || product.getMinimumSpendAmount() != null
                        || product.getTotalUseCount() != null) {
                    throw typeConflict("折扣券不支持面值、最低消费或次数配置");
                }
                if (!items.isEmpty()) throw typeConflict("折扣券不能包含套餐明细");
            }
            case MULTI_USE -> {
                if (product.getTotalUseCount() == null || product.getTotalUseCount() < 2
                        || product.getTotalUseCount() > 100) {
                    throw incomplete("次卡总次数必须在2至100之间");
                }
                if (items.isEmpty() || items.size() > 50) throw incomplete("次卡必须包含1至50条服务明细");
            }
        }
    }

    private void validateDraft(VoucherProductType type, ProductDraftSnapshot draft) {
        long price = draft.priceAmount() == null ? 0L : draft.priceAmount();
        long merchantSubsidy = draft.merchantSubsidyAmount() == null ? 0L : draft.merchantSubsidyAmount();
        long platformDiscount = draft.platformDiscountAmount() == null ? 0L : draft.platformDiscountAmount();
        if (merchantSubsidy + platformDiscount > price) {
            throw incomplete("商家营销补贴与平台优惠合计不能超过商品售价");
        }
        if (draft.saleBeginTime() != null && draft.saleEndTime() != null
                && !draft.saleBeginTime().isBefore(draft.saleEndTime())) {
            throw incomplete("销售开始时间必须早于结束时间");
        }
        if (draft.validityType() == null) {
            if (draft.validBeginTime() != null || draft.validEndTime() != null || draft.validDays() != null) {
                throw incomplete("未选择有效期类型时不能填写有效期");
            }
        } else if (draft.validityType() == VoucherValidityType.FIXED_RANGE) {
            if (draft.validDays() != null) throw typeConflict("固定有效期不能填写购买后有效天数");
            if (draft.validBeginTime() != null && draft.validEndTime() != null
                    && !draft.validBeginTime().isBefore(draft.validEndTime())) {
                throw incomplete("固定有效期开始时间必须早于结束时间");
            }
        } else if (draft.validBeginTime() != null || draft.validEndTime() != null) {
            throw typeConflict("购买后有效天数模式不能填写固定有效期");
        }
        if (!draft.reservationRequired() && draft.reservationNotice() != null) {
            throw typeConflict("无需预约时不能填写预约说明");
        }
        switch (type) {
            case PACKAGE -> requireAbsent(draft.faceValueAmount(), draft.minimumSpendAmount(), draft.totalUseCount());
            case CASH -> {
                requireAbsent(draft.totalUseCount());
                if (!draft.packageItems().isEmpty()) throw typeConflict("代金券不能包含套餐明细");
            }
            case DISCOUNT -> {
                requireAbsent(draft.faceValueAmount(), draft.minimumSpendAmount(), draft.totalUseCount());
                if (!draft.packageItems().isEmpty()) throw typeConflict("折扣券不能包含套餐明细");
            }
            case MULTI_USE -> requireAbsent(draft.faceValueAmount(), draft.minimumSpendAmount());
        }
    }

    private List<Long> parseIds(List<String> values) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (int index = 0; index < values.size(); index++) {
            Long value = IdUtils.parse(values.get(index), "detailMediaIds[" + index + "]");
            if (!ids.add(value)) throw incomplete("详情图片不能重复");
        }
        return List.copyOf(ids);
    }

    private List<BusinessDayHoursDTO> normalizeRules(List<BusinessDayHoursDTO> rules) {
        Set<BusinessDayOfWeek> days = EnumSet.noneOf(BusinessDayOfWeek.class);
        List<BusinessDayHoursDTO> normalized = new ArrayList<>();
        for (BusinessDayHoursDTO rule : rules) {
            if (rule == null || rule.dayOfWeek() == null || rule.closed() == null || rule.periods() == null) {
                throw incomplete("可用星期与时段不能为空");
            }
            if (!days.add(rule.dayOfWeek())) throw incomplete("同一个星期不能重复设置");
            if (rule.closed() && !rule.periods().isEmpty()) throw incomplete("休息日不能配置时段");
            List<BusinessPeriodDTO> periods = new ArrayList<>(rule.periods());
            validatePeriods(periods);
            normalized.add(new BusinessDayHoursDTO(rule.dayOfWeek(), rule.closed(), periods));
        }
        return List.copyOf(normalized);
    }

    private void validatePeriods(List<BusinessPeriodDTO> periods) {
        if (periods.size() > 3) throw incomplete("每天最多设置三个时段");
        LocalTime previousClose = null;
        for (BusinessPeriodDTO period : periods) {
            if (period == null) throw incomplete("使用时段不能为空");
            try {
                LocalTime open = LocalTime.parse(period.open());
                LocalTime close = LocalTime.parse(period.close());
                if (!open.isBefore(close)) throw incomplete("每个时段开始时间必须早于结束时间");
                if (previousClose != null && open.isBefore(previousClose)) {
                    throw incomplete("同一天的使用时段不能重叠");
                }
                previousClose = close;
            } catch (DateTimeParseException exception) {
                throw incomplete("使用时段必须为HH:mm格式");
            }
        }
    }

    private void validateCompleteRules(List<BusinessDayHoursDTO> rules) {
        if (rules.size() != BusinessDayOfWeek.values().length) {
            throw incomplete("必须完整设置星期一至星期日");
        }
        Set<BusinessDayOfWeek> days = EnumSet.noneOf(BusinessDayOfWeek.class);
        boolean usable = false;
        for (BusinessDayHoursDTO rule : rules) {
            if (rule == null || rule.dayOfWeek() == null || rule.closed() == null || rule.periods() == null) {
                throw incomplete("可用星期与时段不能为空");
            }
            if (!days.add(rule.dayOfWeek())) throw incomplete("同一个星期不能重复设置");
            validatePeriods(rule.periods());
            if (!rule.closed() && !rule.periods().isEmpty()) usable = true;
        }
        if (!usable) throw incomplete("至少一个可用日必须包含使用时段");
    }

    private List<LocalDate> distinctDates(List<LocalDate> dates) {
        LinkedHashSet<LocalDate> distinct = new LinkedHashSet<>();
        for (LocalDate date : dates) {
            if (date == null) throw incomplete("不可用日期不能为空");
            if (!distinct.add(date)) throw incomplete("不可用日期不能重复");
        }
        return List.copyOf(distinct);
    }

    private List<MerchantVoucherPackageItemDTO> normalizeItems(List<MerchantVoucherPackageItemDTO> values) {
        List<MerchantVoucherPackageItemDTO> normalized = new ArrayList<>();
        for (MerchantVoucherPackageItemDTO value : values) {
            if (value == null) throw incomplete("套餐明细不能为空");
            String name = normalize(value.name());
            String unit = normalize(value.unit());
            if (name == null || name.length() > 80 || unit == null || unit.length() > 16) {
                throw incomplete("套餐明细名称或单位无效");
            }
            if (value.quantity() < 1 || value.quantity() > 999) throw incomplete("套餐明细数量无效");
            if (value.unitPriceAmount() != null && value.unitPriceAmount() < 0) {
                throw incomplete("套餐明细单价不能为负数");
            }
            normalized.add(new MerchantVoucherPackageItemDTO(
                    name, value.quantity(), unit, value.unitPriceAmount()));
        }
        return List.copyOf(normalized);
    }

    private List<VoucherProductDetailDTO> normalizeDetails(List<VoucherProductDetailDTO> values) {
        List<VoucherProductDetailDTO> normalized = new ArrayList<>();
        int order = 0;
        for (VoucherProductDetailDTO value : values) {
            normalized.add(new VoucherProductDetailDTO(normalize(value.sectionType()), normalize(value.title()),
                    normalize(value.content()), value.sortOrder() == null ? order++ : value.sortOrder()));
        }
        return List.copyOf(normalized);
    }

    private List<VoucherProductTagDTO> normalizeTags(List<VoucherProductTagDTO> values) {
        List<VoucherProductTagDTO> normalized = new ArrayList<>();
        int order = 0;
        for (VoucherProductTagDTO value : values) {
            String icon = normalize(value.iconKey());
            if (!ICON_KEYS.contains(icon)) icon = "info";
            normalized.add(new VoucherProductTagDTO(normalize(value.text()), icon,
                    normalize(value.colorToken()), value.sortOrder() == null ? order++ : value.sortOrder()));
        }
        return List.copyOf(normalized);
    }

    private VoucherProductCashRuleDTO normalize(VoucherProductCashRuleDTO value) {
        return value == null ? null : new VoucherProductCashRuleDTO(
                value.faceValueAmount(), value.minimumSpendAmount(), normalize(value.description()));
    }

    private VoucherProductDiscountRuleDTO normalize(VoucherProductDiscountRuleDTO value) {
        return value == null ? null : new VoucherProductDiscountRuleDTO(normalize(value.discountText()),
                normalize(value.applicableScope()), normalize(value.usagePeriodText()), normalize(value.description()));
    }

    private VoucherProductMultiUseRuleDTO normalize(VoucherProductMultiUseRuleDTO value) {
        return value == null ? null : new VoucherProductMultiUseRuleDTO(
                value.totalUseCount(), normalize(value.useUnit()), normalize(value.description()));
    }

    private VoucherValidityType parseOptional(String value) {
        if (!StringUtils.hasText(value)) return null;
        try {
            return VoucherValidityType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "有效期类型无效");
        }
    }

    private VoucherValidityType requiredValidity(String value) {
        if (!StringUtils.hasText(value)) throw incomplete("请选择有效期类型");
        try { return VoucherValidityType.valueOf(value); }
        catch (IllegalArgumentException exception) { throw incomplete("有效期类型无效"); }
    }

    private <T> T read(String value, TypeReference<T> type) {
        try { return json.readValue(value == null || value.isBlank() ? "[]" : value, type); }
        catch (RuntimeException exception) { throw new IllegalStateException("团购券结构化字段损坏", exception); }
    }

    private void requireAbsent(Object... values) {
        for (Object value : values) if (value != null) throw typeConflict("当前券型包含不适用字段");
    }

    private String normalize(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private BusinessException incomplete(String message) {
        return BusinessException.badRequest("VOUCHER_PRODUCT_INCOMPLETE", message);
    }

    private BusinessException typeConflict(String message) {
        return BusinessException.badRequest("VOUCHER_PRODUCT_TYPE_CONFLICT", message);
    }
}
