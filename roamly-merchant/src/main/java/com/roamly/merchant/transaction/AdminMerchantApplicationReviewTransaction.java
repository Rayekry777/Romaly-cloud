package com.roamly.merchant.transaction;

import com.roamly.merchant.event.MerchantRealtimeEventStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.merchant.dto.BusinessDayHoursDTO;
import com.roamly.merchant.entity.District;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantApplicationReviewDecision;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.DistrictMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 在merchant自有数据库事务中串行决定申请、门店和游客账号状态。 */
@Service
public class AdminMerchantApplicationReviewTransaction {
    private static final TypeReference<List<BusinessDayHoursDTO>> HOURS=new TypeReference<>() {};
    private final MerchantApplicationMapper applications;
    private final MerchantAccountMapper accounts;
    private final ShopMapper shops;
    private final DistrictMapper districts;
    private final MerchantRealtimeEventStore realtimeEvents;
    private final MerchantDiscoveryEventStore discoveryEvents;
    private final JsonMapper json=JsonMapper.builder().build();

    public AdminMerchantApplicationReviewTransaction(MerchantApplicationMapper applications,
            MerchantAccountMapper accounts,ShopMapper shops,DistrictMapper districts,
            MerchantRealtimeEventStore realtimeEvents,MerchantDiscoveryEventStore discoveryEvents) {
        this.applications=applications;this.accounts=accounts;this.shops=shops;this.districts=districts;
        this.realtimeEvents=realtimeEvents;this.discoveryEvents=discoveryEvents;
    }

    /** 锁定申请后创建唯一来源门店并原子推进申请和账号。 */
    @Transactional
    public ReviewCommit approve(Long applicationId,String idempotencyKey,String fingerprint,
            int expectedVersion,Long reviewerAdminId,String traceId) {
        MerchantApplication application=requireApplicationForUpdate(applicationId);
        ReviewCommit replay=replay(application,idempotencyKey,fingerprint,MerchantApplicationReviewDecision.APPROVAL);
        if(replay!=null) return replay;
        requirePendingVersion(application,expectedVersion);
        validateComplete(application);
        LocalDateTime now=LocalDateTime.now();
        Shop shop=createShop(application,now);
        int applicationAffected=applications.update(null,new UpdateWrapper<MerchantApplication>()
            .eq("id",applicationId).eq("status",MerchantApplicationStatus.PENDING.name())
            .eq("version",expectedVersion).set("status",MerchantApplicationStatus.APPROVED.name())
            .set("review_decision",MerchantApplicationReviewDecision.APPROVAL.name())
            .set("review_idempotency_key",idempotencyKey).set("review_request_fingerprint",fingerprint)
            .set("reviewer_admin_id",reviewerAdminId).set("reviewed_at",now)
            .set("rejection_reason",null).set("approved_shop_id",shop.getId()).setSql("version=version+1"));
        requireApplicationUpdated(applicationAffected);
        int accountAffected=accounts.update(null,new UpdateWrapper<MerchantAccount>()
            .eq("id",application.getMerchantAccountId()).eq("role",MerchantRole.VISITOR.name())
            .eq("status",MerchantAccountStatus.PENDING.name()).isNull("shop_id")
            .set("role",MerchantRole.TENANT.name()).set("status",MerchantAccountStatus.ACTIVE.name())
            .set("shop_id",shop.getId()).set("disabled_source",null).set("disabled_reason",null)
            .set("disabled_at",null).setSql("version=version+1"));
        requireAccountUpdated(accountAffected);
        MerchantApplication committed=applications.selectById(applicationId);
        realtimeEvents.appendApplicationDecision(committed,shop.getId(),idempotencyKey,traceId);
        discoveryEvents.appendShopChanged(shop.getId(),traceId);
        return new ReviewCommit(committed,shop,application.getMerchantAccountId());
    }

    /** 锁定申请后原子保存驳回原因并推进游客账号状态。 */
    @Transactional
    public ReviewCommit reject(Long applicationId,String idempotencyKey,String fingerprint,
            int expectedVersion,String reason,Long reviewerAdminId,String traceId) {
        MerchantApplication application=requireApplicationForUpdate(applicationId);
        ReviewCommit replay=replay(application,idempotencyKey,fingerprint,MerchantApplicationReviewDecision.REJECTION);
        if(replay!=null) return replay;
        requirePendingVersion(application,expectedVersion);
        LocalDateTime now=LocalDateTime.now();
        int applicationAffected=applications.update(null,new UpdateWrapper<MerchantApplication>()
            .eq("id",applicationId).eq("status",MerchantApplicationStatus.PENDING.name())
            .eq("version",expectedVersion).set("status",MerchantApplicationStatus.REJECTED.name())
            .set("review_decision",MerchantApplicationReviewDecision.REJECTION.name())
            .set("review_idempotency_key",idempotencyKey).set("review_request_fingerprint",fingerprint)
            .set("reviewer_admin_id",reviewerAdminId).set("reviewed_at",now)
            .set("rejection_reason",reason).set("approved_shop_id",null).setSql("version=version+1"));
        requireApplicationUpdated(applicationAffected);
        int accountAffected=accounts.update(null,new UpdateWrapper<MerchantAccount>()
            .eq("id",application.getMerchantAccountId()).eq("role",MerchantRole.VISITOR.name())
            .eq("status",MerchantAccountStatus.PENDING.name()).isNull("shop_id")
            .set("status",MerchantAccountStatus.REJECTED.name()).set("shop_id",null)
            .set("disabled_source",null).set("disabled_reason",null).set("disabled_at",null)
            .setSql("version=version+1"));
        requireAccountUpdated(accountAffected);
        MerchantApplication committed=applications.selectById(applicationId);
        realtimeEvents.appendApplicationDecision(committed,null,idempotencyKey,traceId);
        return new ReviewCommit(committed,null,application.getMerchantAccountId());
    }

    private ReviewCommit replay(MerchantApplication application,String key,String fingerprint,
            MerchantApplicationReviewDecision decision) {
        if(!Set.of(MerchantApplicationStatus.APPROVED.name(),MerchantApplicationStatus.REJECTED.name())
                .contains(application.getStatus())) return null;
        if(!key.equals(application.getReviewIdempotencyKey()))
            throw BusinessException.conflict("MERCHANT_APPLICATION_ALREADY_REVIEWED","商户申请已由其他命令处理");
        if(!fingerprint.equals(application.getReviewRequestFingerprint())
                || !decision.name().equals(application.getReviewDecision()))
            throw BusinessException.conflict("MERCHANT_APPLICATION_REVIEW_IDEMPOTENCY_CONFLICT","审核幂等键已用于不同请求");
        Shop shop=application.getApprovedShopId()==null?null:shops.selectById(application.getApprovedShopId());
        return new ReviewCommit(application,shop,application.getMerchantAccountId());
    }

    private MerchantApplication requireApplicationForUpdate(Long id) {
        MerchantApplication value=applications.selectByIdForUpdate(id);
        if(value==null) throw BusinessException.notFound("MERCHANT_APPLICATION_NOT_FOUND","商户申请不存在");
        return value;
    }
    private void requirePendingVersion(MerchantApplication application,int expected) {
        if(!MerchantApplicationStatus.PENDING.name().equals(application.getStatus()))
            throw BusinessException.conflict("MERCHANT_APPLICATION_ALREADY_REVIEWED","商户申请尚未提交或已经处理");
        if(!Objects.equals(application.getVersion(),expected))
            throw BusinessException.conflict("MERCHANT_APPLICATION_REVIEW_VERSION_CONFLICT","申请已被其他操作修改，请重新加载");
    }
    private void validateComplete(MerchantApplication application) {
        Object[] required={application.getShopName(),application.getLicenseNumber(),
            application.getLegalRepresentative(),application.getContactName(),application.getContactPhone(),
            application.getShopTypeId(),application.getCityCode(),application.getDistrict(),application.getAddress(),
            application.getLongitude(),application.getLatitude(),application.getBusinessHoursJson(),
            application.getLicenseMediaId(),application.getSettlementAccountName(),
            application.getSettlementBankName(),application.getSettlementAccountSuffix()};
        if(Arrays.stream(required).anyMatch(Objects::isNull))
            throw BusinessException.badRequest("MERCHANT_APPLICATION_INCOMPLETE","商户申请资料不完整，无法通过");
    }
    private Shop createShop(MerchantApplication application,LocalDateTime now) {
        District district=districts.selectOne(new QueryWrapper<District>().eq("city_code",application.getCityCode())
            .eq("name",application.getDistrict()).eq("status",1).last("LIMIT 1"));
        if(district==null) throw BusinessException.badRequest("MERCHANT_APPLICATION_DISTRICT_INVALID",
            "申请中的区县不属于当前城市或尚未开放");
        Long typeId=application.getShopTypeId();
        Shop shop=new Shop().setName(application.getShopName())
            .setTypeId(Objects.equals(typeId,1L)?106L:Objects.equals(typeId,2L)?208L:typeId)
            .setCityCode(application.getCityCode()).setDistrictCode(district.getCode()).setImages("")
            .setArea(application.getDistrict()).setAddress(application.getAddress())
            .setX(toDouble(application.getLongitude())).setY(toDouble(application.getLatitude()))
            .setAvgPrice(0L).setSold(0).setComments(0).setScore(0).setOpenHours(openHours(application))
            .setStatus(ShopStatus.ACTIVE.name()).setSourceApplicationId(application.getId())
            .setBusinessHoursJson(application.getBusinessHoursJson()).setActivatedAt(now).setVersion(0)
            .setDiscoveryVersion(1L);
        try {
            if(shops.insert(shop)!=1) throw new IllegalStateException("审核门店创建失败");
        } catch(DuplicateKeyException exception) {
            throw BusinessException.conflict("MERCHANT_APPLICATION_ALREADY_REVIEWED","商户申请已经生成门店");
        }
        return shop;
    }
    private String openHours(MerchantApplication application) {
        return readHours(application.getBusinessHoursJson()).stream()
            .filter(day->!Boolean.TRUE.equals(day.closed())&&!day.periods().isEmpty()).findFirst()
            .map(day->day.periods().getFirst().open()+"-"+day.periods().getLast().close()).orElse(null);
    }
    private List<BusinessDayHoursDTO> readHours(String value) {
        if(!StringUtils.hasText(value)) return List.of();
        try { return json.readValue(value,HOURS); }
        catch(RuntimeException exception) { throw new IllegalStateException("商户结构化字段损坏",exception); }
    }
    private Double toDouble(BigDecimal value) { return value==null?null:value.doubleValue(); }
    private void requireApplicationUpdated(int affected) {
        if(affected!=1) throw BusinessException.conflict("MERCHANT_APPLICATION_REVIEW_VERSION_CONFLICT",
            "申请已被其他操作修改，请重新加载");
    }
    private void requireAccountUpdated(int affected) {
        if(affected!=1) throw BusinessException.conflict("MERCHANT_APPLICATION_ALREADY_REVIEWED",
            "申请账号状态已变化，请重新加载");
    }

    /** 已提交申请决定及后续编排需要的自有域事实。 */
    public record ReviewCommit(MerchantApplication application,Shop shop,Long merchantAccountId) {}
}
