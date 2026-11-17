package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.client.ApplicationReviewAuditGateway;
import com.roamly.merchant.transaction.AdminMerchantApplicationReviewTransaction;

import com.roamly.merchant.dto.MerchantApplicationApprovalDTO;
import com.roamly.merchant.dto.MerchantApplicationRejectionDTO;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.MerchantApplicationReviewDecision;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.service.AdminMerchantApplicationReviewService;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.AdminShopSummaryVO;
import com.roamly.merchant.vo.MerchantApplicationReviewResultVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 在远程权威校验与merchant本地短事务之间编排申请审核，并支持提交后重试。 */
@Slf4j
@Service
public class AdminMerchantApplicationReviewServiceImpl implements AdminMerchantApplicationReviewService {
    private static final TypeReference<List<Long>> IDS=new TypeReference<>() {};
    private final MerchantApplicationMapper applications;
    private final ApplicationMediaGateway media;
    private final AdminMerchantApplicationReviewTransaction transaction;
    private final MerchantAuthService merchantAuth;
    private final ApplicationReviewAuditGateway audit;
    private final IdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json=JsonMapper.builder().build();

    public AdminMerchantApplicationReviewServiceImpl(MerchantApplicationMapper applications,
            ApplicationMediaGateway media,AdminMerchantApplicationReviewTransaction transaction,
            MerchantAuthService merchantAuth,ApplicationReviewAuditGateway audit,
            IdentityClient identity,HttpServletRequest request) {
        this.applications=applications;this.media=media;this.transaction=transaction;
        this.merchantAuth=merchantAuth;this.audit=audit;this.identity=identity;this.request=request;
    }

    /** {@inheritDoc} */
    @Override public MerchantApplicationReviewResultVO approve(AdminAuthority authority,String applicationId,
            String idempotencyKey,MerchantApplicationApprovalDTO command) {
        requireAuthority(authority);
        Long id=IdUtils.parse(applicationId,"applicationId");
        String fingerprint=fingerprint(MerchantApplicationReviewDecision.APPROVAL,id,command.version(),"");
        MerchantApplication current=requireApplication(id);
        if(MerchantApplicationStatus.PENDING.name().equals(current.getStatus())) {
            requireExpectedVersion(current,command.version());
            validateComplete(current);
            media.snapshot(mediaCommand(current));
        }
        var committed=transaction.approve(id,idempotencyKey,fingerprint,command.version(),parseAdmin(authority.id()),
            AdminAuthorityService.context(request).requestId());
        finish(committed,"MERCHANT_APPLICATION_APPROVED",idempotencyKey,
            auditReason(idempotencyKey,command.version(),command.version()+1,null));
        log.info("[商户审核] 申请审核通过，applicationId={}，shopId={}，adminId={}",id,
            committed.shop()==null?null:committed.shop().getId(),committed.application().getReviewerAdminId());
        return result(committed);
    }

    /** {@inheritDoc} */
    @Override public MerchantApplicationReviewResultVO reject(AdminAuthority authority,String applicationId,
            String idempotencyKey,MerchantApplicationRejectionDTO command) {
        requireAuthority(authority);
        Long id=IdUtils.parse(applicationId,"applicationId");
        String reason=requireReason(command.reason());
        String fingerprint=fingerprint(MerchantApplicationReviewDecision.REJECTION,id,command.version(),reason);
        var committed=transaction.reject(id,idempotencyKey,fingerprint,command.version(),reason,parseAdmin(authority.id()),
            AdminAuthorityService.context(request).requestId());
        finish(committed,"MERCHANT_APPLICATION_REJECTED",idempotencyKey,
            auditReason(idempotencyKey,command.version(),command.version()+1,reason));
        log.info("[商户审核] 申请审核驳回，applicationId={}，adminId={}",id,
            committed.application().getReviewerAdminId());
        return result(committed);
    }

    private void finish(AdminMerchantApplicationReviewTransaction.ReviewCommit committed,
            String action,String idempotencyKey,String reason) {
        merchantAuth.invalidateAllSessions(List.of(committed.merchantAccountId()));
        MerchantApplication application=committed.application();
        audit.recordDecision(application.getReviewerAdminId().toString(),application.getId().toString(),
            action,idempotencyKey,reason);
    }

    private MerchantApplicationReviewResultVO result(
            AdminMerchantApplicationReviewTransaction.ReviewCommit committed) {
        MerchantApplication application=committed.application();
        MerchantApplicationStatus status=MerchantApplicationStatus.valueOf(application.getStatus());
        MerchantApplicationReviewDecision decision=MerchantApplicationReviewDecision.valueOf(application.getReviewDecision());
        Shop shop=committed.shop();
        AdminShopSummaryVO summary=null;
        if(shop!=null) {
            ShopStatus shopStatus=ShopStatus.valueOf(shop.getStatus());
            summary=new AdminShopSummaryVO(shop.getId().toString(),shop.getName(),shopStatus,shopStatus.label(),shop.getAddress());
        }
        return new MerchantApplicationReviewResultVO(application.getId().toString(),status,status.label(),
            decision,decision.label(),application.getReviewerAdminId().toString(),
            reviewerName(application.getReviewerAdminId()),application.getReviewedAt(),application.getVersion(),summary);
    }

    private String reviewerName(Long reviewerId) {
        var context=AdminAuthorityService.context(request);
        try { return identity.adminSummary(reviewerId.toString(),context.requestId(),context.traceparent()).displayName(); }
        catch(FeignException exception) {
            String code="";
            try { code=json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch(RuntimeException ignored) { }
            if(exception.status()==404&&code.equals("ADMIN_NOT_FOUND")) return null;
            log.warn("[入驻审核] identity摘要调用失败，status={}",exception.status());
            throw new BusinessException(503,"ADMIN_SUMMARY_SERVICE_UNAVAILABLE","管理员摘要服务暂不可用");
        }
    }

    private MerchantApplication requireApplication(Long id) {
        MerchantApplication value=applications.selectById(id);
        if(value==null) throw BusinessException.notFound("MERCHANT_APPLICATION_NOT_FOUND","商户申请不存在");
        return value;
    }
    private void requireExpectedVersion(MerchantApplication application,Integer expected) {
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
    private ApplicationMediaCommand mediaCommand(MerchantApplication application) {
        return new ApplicationMediaCommand(application.getMerchantAccountId().toString(),application.getId().toString(),
            application.getLicenseMediaId().toString(),galleryIds(application).stream().map(Object::toString).toList());
    }
    private List<Long> galleryIds(MerchantApplication application) {
        if(!StringUtils.hasText(application.getGalleryMediaIdsJson())) return List.of();
        try { return json.readValue(application.getGalleryMediaIdsJson(),IDS); }
        catch(RuntimeException exception) { throw new IllegalStateException("商户结构化字段损坏",exception); }
    }
    private String requireReason(String value) {
        String reason=StringUtils.hasText(value)?value.trim():null;
        if(reason==null||reason.length()>500)
            throw BusinessException.badRequest("INVALID_ARGUMENT","原因长度必须为1至500字");
        return reason;
    }
    private Long parseAdmin(String value) {
        try { return Long.parseLong(value); }
        catch(NumberFormatException exception) { throw new IllegalStateException("identity返回了非法管理员ID",exception); }
    }
    private String fingerprint(MerchantApplicationReviewDecision decision,Long id,int version,String reason) {
        return sha256(decision.name()+"\n"+id+"\n"+version+"\n"+reason);
    }
    private String auditReason(String key,int before,int after,String reason) {
        String value="idempotencyKey="+key+";version="+before+"->"+after+";affectedAccounts=1";
        return reason==null?value:value+";reason="+reason;
    }
    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private void requireAuthority(AdminAuthority authority) {
        if(authority==null||!authority.permissions().contains("MERCHANT_APPLICATION_REVIEW"))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN","当前管理员无权执行该操作");
    }
}
