package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.ApplicationSubmissionRecoveryStore;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.merchant.dto.BusinessDayHoursDTO;
import com.roamly.merchant.dto.BusinessPeriodDTO;
import com.roamly.merchant.dto.MerchantApplicationSaveDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.District;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.BusinessDayOfWeek;
import com.roamly.merchant.enums.BusinessMediaPurpose;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.DistrictMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.service.MerchantApplicationService;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.vo.BusinessMediaVO;
import com.roamly.merchant.vo.MerchantApplicationVO;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.roamly.merchant.service.MerchantApplicationServiceSupport;

/** 保留单体入驻状态机，并通过platform权威命令维护跨服务媒体事实。 */
@Slf4j
@Service
public class MerchantApplicationServiceImpl implements MerchantApplicationService {
    private static final TypeReference<List<BusinessDayHoursDTO>> HOURS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<Long>> IDS_TYPE = new TypeReference<>() {};

    private final MerchantAuthService merchantAuthService;
    private final ApplicationMediaGateway mediaGateway;
    private final MerchantApplicationMapper applicationMapper;
    private final MerchantAccountMapper merchantAccountMapper;
    private final CityMapper cityMapper;
    private final DistrictMapper districtMapper;
    private final ShopTypeMapper shopTypeMapper;
    private final ApplicationSubmissionRecoveryStore submissionRecovery;
    private final JsonMapper json = JsonMapper.builder().build();

    public MerchantApplicationServiceImpl(
            MerchantAuthService merchantAuthService,
            ApplicationMediaGateway mediaGateway,
            MerchantApplicationMapper applicationMapper,
            MerchantAccountMapper merchantAccountMapper,
            CityMapper cityMapper,
            DistrictMapper districtMapper,
            ShopTypeMapper shopTypeMapper,
            ApplicationSubmissionRecoveryStore submissionRecovery) {
        this.merchantAuthService = merchantAuthService;
        this.mediaGateway = mediaGateway;
        this.applicationMapper = applicationMapper;
        this.merchantAccountMapper = merchantAccountMapper;
        this.cityMapper = cityMapper;
        this.districtMapper = districtMapper;
        this.shopTypeMapper = shopTypeMapper;
        this.submissionRecovery = submissionRecovery;
    }

    @Override
    public MerchantApplicationVO current() {
        MerchantAccount account = requireApplicant();
        MerchantApplication application = findByAccount(account.getId());
        if (application == null) return null;
        return toView(application, mediaGateway.snapshot(mediaCommand(application)));
    }

    /** 本地修改只有在platform校验与续租成功后才提交；失败时merchant事务整体回滚。 */
    @Override
    @Transactional
    public MerchantApplicationVO saveDraft(MerchantApplicationSaveDTO request) {
        MerchantAccount current = requireEditableApplicant();
        MerchantAccount account = merchantAccountMapper.selectByIdForUpdate(current.getId());
        if (!isVisitorWithoutShop(account)) throw stateConflict();
        DraftSnapshot snapshot = snapshot(request);
        validateBusinessReferences(snapshot);
        MerchantApplication existing = findByAccount(account.getId());
        MerchantApplication application;
        if (existing == null) {
            if (request.version() != 0) throw versionConflict();
            application = createDraft(account.getId(), snapshot);
        } else {
            application = updateDraft(existing, request.version(), snapshot);
        }
        String renewKey = "application-renew:" + application.getId() + ":" + application.getVersion();
        ApplicationMediaSnapshot media = mediaGateway.renew(renewKey, mediaCommand(application));
        if (MerchantAccountStatus.REJECTED.name().equals(account.getStatus())) {
            int affected = merchantAccountMapper.update(null, new UpdateWrapper<MerchantAccount>()
                    .eq("id", account.getId())
                    .eq("status", MerchantAccountStatus.REJECTED.name())
                    .set("status", MerchantAccountStatus.NOT_APPLIED.name())
                    .set("disabled_source", null)
                    .set("disabled_reason", null)
                    .set("disabled_at", null)
                    .setSql("version=version+1"));
            if (affected != 1) throw stateConflict();
        }
        log.info("[商户入驻] 草稿保存成功，merchantAccountId={}，applicationId={}，version={}",
                account.getId(), application.getId(), application.getVersion());
        return toView(application, media);
    }

    /** platform先幂等绑定；merchant本地状态随后原子推进，成功响应前两侧事实均可读。 */
    @Override
    @Transactional
    public MerchantApplicationVO submit(String idempotencyKey) {
        MerchantAccount current = requireApplicant();
        MerchantAccount account = merchantAccountMapper.selectByIdForUpdate(current.getId());
        if (!isVisitorWithoutShop(account)) throw stateConflict();
        MerchantApplication application = applicationMapper.selectByAccountForUpdate(account.getId());
        if (application == null) {
            throw BusinessException.badRequest("MERCHANT_APPLICATION_INCOMPLETE", "请先保存入驻草稿");
        }
        if (MerchantApplicationStatus.PENDING.name().equals(application.getStatus())) {
            if (idempotencyKey.equals(application.getSubmissionIdempotencyKey())) {
                return toView(application, mediaGateway.snapshot(mediaCommand(application)));
            }
            throw BusinessException.conflict("MERCHANT_APPLICATION_IDEMPOTENCY_CONFLICT", "入驻申请已经提交");
        }
        if (!MerchantApplicationStatus.DRAFT.name().equals(application.getStatus())
                || !MerchantAccountStatus.NOT_APPLIED.name().equals(account.getStatus())) {
            throw stateConflict();
        }

        DraftSnapshot snapshot = snapshot(application);
        validateComplete(snapshot);
        validateBusinessReferences(snapshot);
        ApplicationMediaCommand command = mediaCommand(application);
        var intent = submissionRecovery.prepare(application.getId(), account.getId(), application.getVersion(),
                idempotencyKey, command, mediaGateway.traceId());
        ApplicationMediaSnapshot media;
        try {
            media = mediaGateway.bind(bindingKey(application.getId(), idempotencyKey), command);
        } catch (BusinessException exception) {
            if (exception.status() < 500) submissionRecovery.cancel(intent.eventId(), exception.code());
            throw exception;
        }
        LocalDateTime now = LocalDateTime.now();
        int applicationAffected = applicationMapper.update(null, new UpdateWrapper<MerchantApplication>()
                .eq("id", application.getId())
                .eq("status", MerchantApplicationStatus.DRAFT.name())
                .eq("version", application.getVersion())
                .set("status", MerchantApplicationStatus.PENDING.name())
                .set("submission_idempotency_key", idempotencyKey)
                .set("submitted_at", now)
                .setSql("version=version+1"));
        if (applicationAffected != 1) throw versionConflict();
        int accountAffected = merchantAccountMapper.update(null, new UpdateWrapper<MerchantAccount>()
                .eq("id", account.getId())
                .eq("status", MerchantAccountStatus.NOT_APPLIED.name())
                .set("status", MerchantAccountStatus.PENDING.name())
                .setSql("version=version+1"));
        if (accountAffected != 1) throw stateConflict();
        submissionRecovery.confirm(intent.eventId(), intent.fingerprint());
        MerchantApplication submitted = applicationMapper.selectById(application.getId());
        log.info("[商户入驻] 申请提交成功，merchantAccountId={}，applicationId={}",
                account.getId(), application.getId());
        return toView(submitted, media);
    }

    private MerchantApplication createDraft(Long accountId, DraftSnapshot snapshot) {
        MerchantApplication application = apply(new MerchantApplication()
                .setMerchantAccountId(accountId)
                .setStatus(MerchantApplicationStatus.DRAFT.name())
                .setVersion(0), snapshot);
        try {
            if (applicationMapper.insert(application) != 1) throw new IllegalStateException("入驻草稿创建失败");
        } catch (DuplicateKeyException exception) {
            throw versionConflict();
        }
        return applicationMapper.selectById(application.getId());
    }

    private MerchantApplication updateDraft(
            MerchantApplication existing, Integer expectedVersion, DraftSnapshot snapshot) {
        if (!Set.of(MerchantApplicationStatus.DRAFT.name(), MerchantApplicationStatus.REJECTED.name())
                .contains(existing.getStatus())) {
            throw BusinessException.conflict("MERCHANT_APPLICATION_NOT_EDITABLE", "当前入驻申请不可编辑");
        }
        UpdateWrapper<MerchantApplication> update = new UpdateWrapper<MerchantApplication>()
                .eq("id", existing.getId())
                .eq("version", expectedVersion)
                .in("status", MerchantApplicationStatus.DRAFT.name(), MerchantApplicationStatus.REJECTED.name())
                .set("status", MerchantApplicationStatus.DRAFT.name())
                .set("shop_name", snapshot.shopName())
                .set("license_number", snapshot.licenseNumber())
                .set("legal_representative", snapshot.legalRepresentative())
                .set("contact_name", snapshot.contactName())
                .set("contact_phone", snapshot.contactPhone())
                .set("shop_type_id", snapshot.shopTypeId())
                .set("city_code", snapshot.cityCode())
                .set("district", snapshot.district())
                .set("address", snapshot.address())
                .set("longitude", snapshot.longitude())
                .set("latitude", snapshot.latitude())
                .set("business_hours_json", write(snapshot.businessHours()))
                .set("license_media_id", snapshot.licenseMediaId())
                .set("gallery_media_ids_json", write(snapshot.galleryMediaIds()))
                .set("settlement_account_name", snapshot.settlementAccountName())
                .set("settlement_bank_name", snapshot.settlementBankName())
                .set("settlement_account_suffix", snapshot.settlementAccountSuffix())
                .set("rejection_reason", null)
                .set("submission_idempotency_key", null)
                .set("submitted_at", null)
                .set("reviewed_at", null)
                .set("reviewer_admin_id", null)
                .set("review_decision", null)
                .set("review_idempotency_key", null)
                .set("review_request_fingerprint", null)
                .set("approved_shop_id", null)
                .setSql("version=version+1");
        if (applicationMapper.update(null, update) != 1) throw versionConflict();
        return applicationMapper.selectById(existing.getId());
    }

    private MerchantApplication apply(MerchantApplication target, DraftSnapshot snapshot) {
        return target.setShopName(snapshot.shopName())
                .setLicenseNumber(snapshot.licenseNumber())
                .setLegalRepresentative(snapshot.legalRepresentative())
                .setContactName(snapshot.contactName())
                .setContactPhone(snapshot.contactPhone())
                .setShopTypeId(snapshot.shopTypeId())
                .setCityCode(snapshot.cityCode())
                .setDistrict(snapshot.district())
                .setAddress(snapshot.address())
                .setLongitude(snapshot.longitude())
                .setLatitude(snapshot.latitude())
                .setBusinessHoursJson(write(snapshot.businessHours()))
                .setLicenseMediaId(snapshot.licenseMediaId())
                .setGalleryMediaIdsJson(write(snapshot.galleryMediaIds()))
                .setSettlementAccountName(snapshot.settlementAccountName())
                .setSettlementBankName(snapshot.settlementBankName())
                .setSettlementAccountSuffix(snapshot.settlementAccountSuffix());
    }

    private DraftSnapshot snapshot(MerchantApplicationSaveDTO request) {
        List<BusinessDayHoursDTO> hours = request.businessHours() == null ? List.of() : request.businessHours();
        validateHours(hours, false);
        Long typeId = parseId(request.shopTypeId(), "shopTypeId");
        Long licenseId = parseId(request.licenseMediaId(), "licenseMediaId");
        List<Long> galleryIds = request.galleryMediaIds().stream()
                .map(value -> requiredId(value, "galleryMediaIds")).toList();
        return new DraftSnapshot(clean(request.shopName()), clean(request.licenseNumber()),
                clean(request.legalRepresentative()), clean(request.contactName()), clean(request.contactPhone()),
                typeId, clean(request.cityCode()), clean(request.district()), clean(request.address()),
                request.longitude(), request.latitude(), hours, licenseId, galleryIds,
                clean(request.settlementAccountName()), clean(request.settlementBankName()),
                clean(request.settlementAccountSuffix()));
    }

    private DraftSnapshot snapshot(MerchantApplication application) {
        return new DraftSnapshot(application.getShopName(), application.getLicenseNumber(),
                application.getLegalRepresentative(), application.getContactName(), application.getContactPhone(),
                application.getShopTypeId(), application.getCityCode(), application.getDistrict(),
                application.getAddress(), application.getLongitude(), application.getLatitude(),
                read(application.getBusinessHoursJson(), HOURS_TYPE, List.of()), application.getLicenseMediaId(),
                read(application.getGalleryMediaIdsJson(), IDS_TYPE, List.of()),
                application.getSettlementAccountName(), application.getSettlementBankName(),
                application.getSettlementAccountSuffix());
    }

    private void validateComplete(DraftSnapshot value) {
        List<String> missing = new ArrayList<>();
        require(value.shopName(), "shopName", missing);
        require(value.licenseNumber(), "licenseNumber", missing);
        require(value.legalRepresentative(), "legalRepresentative", missing);
        require(value.contactName(), "contactName", missing);
        require(value.contactPhone(), "contactPhone", missing);
        if (value.shopTypeId() == null) missing.add("shopTypeId");
        require(value.cityCode(), "cityCode", missing);
        require(value.district(), "district", missing);
        require(value.address(), "address", missing);
        if (value.longitude() == null) missing.add("longitude");
        if (value.latitude() == null) missing.add("latitude");
        if (value.licenseMediaId() == null) missing.add("licenseMediaId");
        require(value.settlementAccountName(), "settlementAccountName", missing);
        require(value.settlementBankName(), "settlementBankName", missing);
        require(value.settlementAccountSuffix(), "settlementAccountSuffix", missing);
        validateHours(value.businessHours(), true);
        if (!missing.isEmpty()) {
            throw BusinessException.badRequest(
                    "MERCHANT_APPLICATION_INCOMPLETE", "入驻资料不完整：" + String.join(",", missing));
        }
    }

    private void validateHours(List<BusinessDayHoursDTO> hours, boolean complete) {
        EnumSet<BusinessDayOfWeek> days = EnumSet.noneOf(BusinessDayOfWeek.class);
        for (BusinessDayHoursDTO day : hours) {
            if (!days.add(day.dayOfWeek())) {
                throw incomplete("营业时间星期不能重复");
            }
            if (Boolean.TRUE.equals(day.closed())) {
                if (!day.periods().isEmpty()) throw incomplete("休息日不能包含营业时段");
                continue;
            }
            if (day.periods().isEmpty() || day.periods().size() > 3) {
                throw incomplete("营业日必须包含一至三个时段");
            }
            List<TimeRange> ranges = day.periods().stream().map(this::range).sorted().toList();
            for (int index = 1; index < ranges.size(); index++) {
                if (ranges.get(index).start().isBefore(ranges.get(index - 1).end())) {
                    throw incomplete("同一天营业时段不能重叠");
                }
            }
        }
        if (complete && !days.equals(EnumSet.allOf(BusinessDayOfWeek.class))) {
            throw incomplete("必须填写星期一至星期日营业时间");
        }
    }

    private TimeRange range(BusinessPeriodDTO period) {
        try {
            LocalTime start = LocalTime.parse(period.open());
            LocalTime end = LocalTime.parse(period.close());
            if (!start.isBefore(end)) throw new DateTimeParseException("结束时间必须晚于开始时间", period.close(), 0);
            return new TimeRange(start, end);
        } catch (DateTimeParseException exception) {
            throw incomplete("营业时段格式或先后顺序无效");
        }
    }

    private void validateBusinessReferences(DraftSnapshot value) {
        if (value.cityCode() != null) {
            City city = cityMapper.selectOne(new QueryWrapper<City>()
                    .eq("code", value.cityCode()).eq("status", 1));
            if (city == null) throw incomplete("所选城市不可用");
        }
        if (value.cityCode() != null && value.district() != null) {
            District district = districtMapper.selectOne(new QueryWrapper<District>()
                    .eq("city_code", value.cityCode()).eq("name", value.district())
                    .eq("status", 1).last("LIMIT 1"));
            if (district == null) throw incomplete("所选区县不属于当前城市或尚未开放");
        }
        if (value.shopTypeId() != null) {
            ShopType type = shopTypeMapper.selectById(value.shopTypeId());
            if (type == null || type.getParentId() == null) throw incomplete("请选择有效的二级门店类目");
        }
    }

    private MerchantAccount requireApplicant() {
        MerchantAccount account = merchantAuthService.requireCurrentAccount();
        if (!MerchantRole.VISITOR.name().equals(account.getRole())) {
            throw BusinessException.forbidden("MERCHANT_FORBIDDEN", "仅游客可访问入驻申请");
        }
        return account;
    }

    private MerchantAccount requireEditableApplicant() {
        MerchantAccount account = requireApplicant();
        MerchantAccountStatus status = MerchantAccountStatus.valueOf(account.getStatus());
        if (status != MerchantAccountStatus.NOT_APPLIED && status != MerchantAccountStatus.REJECTED) {
            throw BusinessException.conflict("MERCHANT_APPLICATION_NOT_EDITABLE", "当前入驻申请不可编辑");
        }
        return account;
    }

    private boolean isVisitorWithoutShop(MerchantAccount account) {
        return account != null && MerchantRole.VISITOR.name().equals(account.getRole()) && account.getShopId() == null;
    }

    private MerchantApplication findByAccount(Long accountId) {
        return applicationMapper.selectOne(new QueryWrapper<MerchantApplication>().eq("merchant_account_id", accountId));
    }

    private ApplicationMediaCommand mediaCommand(MerchantApplication application) {
        List<Long> gallery = read(application.getGalleryMediaIdsJson(), IDS_TYPE, List.of());
        return new ApplicationMediaCommand(application.getMerchantAccountId().toString(), application.getId().toString(),
                application.getLicenseMediaId() == null ? null : application.getLicenseMediaId().toString(),
                gallery.stream().map(String::valueOf).toList());
    }

    private MerchantApplicationVO toView(MerchantApplication application, ApplicationMediaSnapshot snapshot) {
        List<BusinessDayHoursDTO> hours = read(application.getBusinessHoursJson(), HOURS_TYPE, List.of());
        List<Long> galleryIds = read(application.getGalleryMediaIdsJson(), IDS_TYPE, List.of());
        Map<String, BusinessMediaVO> byId = new HashMap<>();
        snapshot.media().stream().map(this::mediaView).forEach(item -> byId.put(item.id(), item));
        BusinessMediaVO license = application.getLicenseMediaId() == null
                ? null : byId.get(application.getLicenseMediaId().toString());
        List<BusinessMediaVO> gallery = galleryIds.stream().map(id -> byId.get(id.toString())).toList();
        MerchantApplicationStatus status = MerchantApplicationStatus.valueOf(application.getStatus());
        return new MerchantApplicationVO(application.getId().toString(), status, status.label(),
                application.getShopName(), application.getLicenseNumber(), application.getLegalRepresentative(),
                application.getContactName(), application.getContactPhone(),
                application.getShopTypeId() == null ? null : application.getShopTypeId().toString(),
                application.getCityCode(), application.getDistrict(), application.getAddress(),
                application.getLongitude(), application.getLatitude(), hours, license, gallery,
                application.getSettlementAccountName(), application.getSettlementBankName(),
                application.getSettlementAccountSuffix(), application.getRejectionReason(), application.getVersion(),
                application.getSubmittedAt(), application.getReviewedAt(), application.getCreateTime(),
                application.getUpdateTime());
    }

    private BusinessMediaVO mediaView(BusinessMediaSummary media) {
        BusinessMediaPurpose purpose = BusinessMediaPurpose.valueOf(media.purpose());
        return new BusinessMediaVO(media.id(), purpose, media.purposeLabel(), media.originalFilename(),
                media.mimeType(), media.byteSize(), media.width(), media.height(), media.contentUrl(), media.expiresAt());
    }

    private String bindingKey(Long applicationId, String externalKey) {
        return MerchantApplicationServiceSupport.bindingKey(applicationId, externalKey);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("入驻结构化字段序列化失败", exception);
        }
    }

    private <T> T read(String value, TypeReference<T> type, T empty) {
        if (!StringUtils.hasText(value)) return empty;
        try {
            return json.readValue(value, type);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("入驻结构化字段损坏", exception);
        }
    }

    private Long parseId(String value, String field) {
        return value == null ? null : requiredId(value, field);
    }

    private Long requiredId(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }

    private String clean(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private void require(String value, String field, List<String> missing) {
        if (!StringUtils.hasText(value)) missing.add(field);
    }

    private BusinessException incomplete(String message) {
        return BusinessException.badRequest("MERCHANT_APPLICATION_INCOMPLETE", message);
    }

    private BusinessException versionConflict() {
        return BusinessException.conflict("MERCHANT_APPLICATION_VERSION_CONFLICT", "入驻草稿已更新，请重新加载");
    }

    private BusinessException stateConflict() {
        return BusinessException.conflict("MERCHANT_APPLICATION_STATE_CONFLICT", "入驻申请状态已变化，请重新加载");
    }

    private record TimeRange(LocalTime start, LocalTime end) implements Comparable<TimeRange> {
        @Override public int compareTo(TimeRange other) { return start.compareTo(other.start); }
    }

    private record DraftSnapshot(
            String shopName, String licenseNumber, String legalRepresentative, String contactName,
            String contactPhone, Long shopTypeId, String cityCode, String district, String address,
            BigDecimal longitude, BigDecimal latitude, List<BusinessDayHoursDTO> businessHours,
            Long licenseMediaId, List<Long> galleryMediaIds, String settlementAccountName,
            String settlementBankName, String settlementAccountSuffix) {}
}
