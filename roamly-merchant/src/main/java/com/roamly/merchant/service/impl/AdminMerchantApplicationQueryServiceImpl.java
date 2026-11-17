package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.client.ApplicationReviewAuditGateway;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.merchant.dto.BusinessDayHoursDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.BusinessMediaPurpose;
import com.roamly.merchant.enums.MerchantApplicationReviewDecision;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.AdminMerchantApplicationQueryService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.AdminBusinessMediaVO;
import com.roamly.merchant.vo.MerchantApplicationReviewDetailVO;
import com.roamly.merchant.vo.MerchantApplicationReviewListItemVO;
import com.roamly.merchant.vo.MerchantApplicationReviewRecordVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 只从merchant自有库查询申请，并通过最小内部DTO补齐媒体和审核人。 */
@Slf4j
@Service
public class AdminMerchantApplicationQueryServiceImpl implements AdminMerchantApplicationQueryService {
    private static final TypeReference<List<BusinessDayHoursDTO>> HOURS=new TypeReference<>() {};
    private static final TypeReference<List<Long>> IDS=new TypeReference<>() {};
    private final MerchantApplicationMapper applications;
    private final ShopTypeMapper shopTypes;
    private final CityMapper cities;
    private final ApplicationMediaGateway media;
    private final IdentityClient identity;
    private final ApplicationReviewAuditGateway audit;
    private final HttpServletRequest request;
    private final JsonMapper json=JsonMapper.builder().build();

    public AdminMerchantApplicationQueryServiceImpl(MerchantApplicationMapper applications,
            ShopTypeMapper shopTypes,CityMapper cities,ApplicationMediaGateway media,
            IdentityClient identity,ApplicationReviewAuditGateway audit,HttpServletRequest request) {
        this.applications=applications;this.shopTypes=shopTypes;this.cities=cities;this.media=media;
        this.identity=identity;this.audit=audit;this.request=request;
    }

    /** {@inheritDoc} */
    @Override public PageResult<MerchantApplicationReviewListItemVO> list(AdminAuthority authority,
            MerchantApplicationStatus status,String cityCode,Long shopTypeId,String phone,
            LocalDateTime submittedFrom,LocalDateTime submittedTo,int page,int size) {
        requireAuthority(authority);
        if(submittedFrom!=null && submittedTo!=null && submittedFrom.isAfter(submittedTo))
            throw BusinessException.badRequest("INVALID_ARGUMENT","提交开始时间不能晚于结束时间");
        String cleanCity=clean(cityCode),cleanPhone=clean(phone),statusName=status==null?null:status.name();
        long total=applications.countForAdmin(statusName,cleanCity,shopTypeId,cleanPhone,submittedFrom,submittedTo);
        if(total==0) return new PageResult<>(List.of(),page,size,0);
        long offset=(long)(page-1)*size;
        if(offset>=total) return new PageResult<>(List.of(),page,size,total);
        List<MerchantApplication> records=applications.selectForAdmin(statusName,cleanCity,shopTypeId,
            cleanPhone,submittedFrom,submittedTo,offset,size);
        ReferenceData references=references(records);
        return new PageResult<>(records.stream().map(value->listItem(value,references)).toList(),page,size,total);
    }

    /** {@inheritDoc} */
    @Override public MerchantApplicationReviewDetailVO get(AdminAuthority authority,String applicationId) {
        requireAuthority(authority);
        Long id=IdUtils.parse(applicationId,"applicationId");
        MerchantApplication application=applications.selectById(id);
        if(application==null) throw BusinessException.notFound("MERCHANT_APPLICATION_NOT_FOUND","商户申请不存在");
        MerchantApplicationReviewDetailVO result=detail(application);
        audit.recordSensitiveView(authority.id(),applicationId);
        return result;
    }

    /** {@inheritDoc} */
    @Override public AdminMediaContent readMedia(AdminAuthority authority,String applicationId,String mediaId) {
        requireAuthority(authority);
        Long id=IdUtils.parse(applicationId,"applicationId");
        IdUtils.parse(mediaId,"mediaId");
        if(applications.selectById(id)==null)
            throw BusinessException.notFound("MERCHANT_APPLICATION_NOT_FOUND","商户申请不存在");
        ApplicationMediaGateway.MediaContent content=media.readContent(applicationId,mediaId);
        return new AdminMediaContent(content.content(),content.mimeType(),content.filename());
    }

    private MerchantApplicationReviewDetailVO detail(MerchantApplication application) {
        ShopType type=application.getShopTypeId()==null ? null:shopTypes.selectById(application.getShopTypeId());
        City city=application.getCityCode()==null ? null:cities.selectOne(new QueryWrapper<City>()
            .eq("code",application.getCityCode()).last("LIMIT 1"));
        ApplicationMediaSnapshot snapshot=media.snapshot(new ApplicationMediaCommand(
            IdUtils.format(application.getMerchantAccountId()),IdUtils.format(application.getId()),
            IdUtils.format(application.getLicenseMediaId()),galleryIds(application).stream().map(Object::toString).toList()));
        List<AdminBusinessMediaVO> mediaViews=snapshot.media().stream().map(item->mediaView(application.getId(),item)).toList();
        AdminBusinessMediaVO license=mediaViews.stream().filter(item->item.purpose()==BusinessMediaPurpose.LICENSE)
            .findFirst().orElse(null);
        List<AdminBusinessMediaVO> gallery=mediaViews.stream().filter(item->item.purpose()==BusinessMediaPurpose.GALLERY).toList();
        MerchantApplicationStatus status=MerchantApplicationStatus.valueOf(application.getStatus());
        return new MerchantApplicationReviewDetailVO(IdUtils.format(application.getId()),status,status.label(),
            application.getShopName(),application.getLicenseNumber(),application.getLegalRepresentative(),
            application.getContactName(),application.getContactPhone(),IdUtils.format(application.getShopTypeId()),
            type==null?null:categoryPath(type),application.getCityCode(),city==null?null:city.getName(),
            application.getDistrict(),application.getAddress(),application.getLongitude(),application.getLatitude(),
            read(application.getBusinessHoursJson(),HOURS,List.of()),license,gallery,
            application.getSettlementAccountName(),application.getSettlementBankName(),
            application.getSettlementAccountSuffix(),review(application),IdUtils.format(application.getApprovedShopId()),
            application.getVersion(),application.getSubmittedAt(),application.getCreateTime(),application.getUpdateTime());
    }

    private MerchantApplicationReviewRecordVO review(MerchantApplication application) {
        if(!StringUtils.hasText(application.getReviewDecision())) return null;
        MerchantApplicationReviewDecision decision=MerchantApplicationReviewDecision.valueOf(application.getReviewDecision());
        return new MerchantApplicationReviewRecordVO(decision,decision.label(),
            IdUtils.format(application.getReviewerAdminId()),reviewerName(application.getReviewerAdminId()),
            application.getReviewedAt(),application.getRejectionReason());
    }

    private String reviewerName(Long id) {
        if(id==null) return null;
        var context=AdminAuthorityService.context(request);
        try { return identity.adminSummary(id.toString(),context.requestId(),context.traceparent()).displayName(); }
        catch(FeignException exception) {
            String code="";
            try { code=json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch(RuntimeException ignored) { }
            if(exception.status()==404 && code.equals("ADMIN_NOT_FOUND")) return null;
            log.warn("[入驻审核查询] identity摘要调用失败，status={}",exception.status());
            throw new BusinessException(503,"ADMIN_SUMMARY_SERVICE_UNAVAILABLE","管理员摘要服务暂不可用");
        }
    }

    private AdminBusinessMediaVO mediaView(Long applicationId,BusinessMediaSummary item) {
        BusinessMediaPurpose purpose=BusinessMediaPurpose.valueOf(item.purpose());
        return new AdminBusinessMediaVO(item.id(),purpose,item.purposeLabel(),item.originalFilename(),
            item.mimeType(),item.byteSize(),item.width(),item.height(),
            "/v1/admin/merchant-applications/"+applicationId+"/media/"+item.id()+"/content");
    }

    private MerchantApplicationReviewListItemVO listItem(MerchantApplication application,ReferenceData references) {
        MerchantApplicationStatus status=MerchantApplicationStatus.valueOf(application.getStatus());
        ShopType type=references.types().get(application.getShopTypeId());
        City city=references.cities().get(application.getCityCode());
        return new MerchantApplicationReviewListItemVO(IdUtils.format(application.getId()),status,status.label(),
            application.getShopName(),IdUtils.format(application.getShopTypeId()),
            type==null?null:categoryPath(type,references.types()),application.getCityCode(),
            city==null?null:city.getName(),application.getContactName(),maskPhone(application.getContactPhone()),
            application.getSubmittedAt(),application.getReviewedAt(),application.getVersion());
    }

    private ReferenceData references(List<MerchantApplication> applications) {
        Set<Long> typeIds=applications.stream().map(MerchantApplication::getShopTypeId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long,ShopType> types=typeIds.isEmpty()?new HashMap<>():shopTypes.selectBatchIds(typeIds).stream()
            .collect(Collectors.toMap(ShopType::getId,Function.identity(),(left,right)->left,HashMap::new));
        Set<Long> parentIds=types.values().stream().map(ShopType::getParentId).filter(Objects::nonNull).collect(Collectors.toSet());
        if(!parentIds.isEmpty()) shopTypes.selectBatchIds(parentIds).forEach(value->types.put(value.getId(),value));
        Set<String> cityCodes=applications.stream().map(MerchantApplication::getCityCode).filter(StringUtils::hasText).collect(Collectors.toSet());
        Map<String,City> cityMap=cityCodes.isEmpty()?Map.of():cities.selectList(new QueryWrapper<City>().in("code",cityCodes))
            .stream().collect(Collectors.toMap(City::getCode,Function.identity()));
        return new ReferenceData(types,cityMap);
    }

    private String categoryPath(ShopType type) {
        if(type.getParentId()==null) return type.getName();
        ShopType parent=shopTypes.selectById(type.getParentId());
        return parent==null?type.getName():parent.getName()+" / "+type.getName();
    }
    private String categoryPath(ShopType type,Map<Long,ShopType> types) {
        ShopType parent=types.get(type.getParentId());
        return parent==null?type.getName():parent.getName()+" / "+type.getName();
    }
    private List<Long> galleryIds(MerchantApplication application) {
        return read(application.getGalleryMediaIdsJson(),IDS,List.of());
    }
    private <T> T read(String value,TypeReference<T> type,T empty) {
        if(!StringUtils.hasText(value)) return empty;
        try { return json.readValue(value,type); }
        catch(RuntimeException exception) { throw new IllegalStateException("商户结构化字段损坏",exception); }
    }
    private String clean(String value) { return StringUtils.hasText(value)?value.trim():null; }
    private String maskPhone(String phone) {
        if(!StringUtils.hasText(phone)) return null;
        if(phone.length()<7) return "***";
        return phone.substring(0,3)+"****"+phone.substring(phone.length()-4);
    }
    private void requireAuthority(AdminAuthority authority) {
        if(authority==null || !authority.permissions().contains("MERCHANT_APPLICATION_REVIEW"))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN","当前管理员无权执行该操作");
    }
    private record ReferenceData(Map<Long,ShopType> types,Map<String,City> cities) {}
}
