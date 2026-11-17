package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationReviewAuditGateway;
import com.roamly.merchant.transaction.AdminShopGovernanceTransaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.merchant.dto.BusinessDayHoursDTO;
import com.roamly.merchant.dto.ShopGovernanceDTO;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.AdminShopGovernanceService;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.AdminShopDetailVO;
import com.roamly.merchant.vo.AdminShopGovernanceResultVO;
import com.roamly.merchant.vo.AdminShopListItemVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 查询merchant自有门店，并编排本地治理事务、会话失效和跨服务审计。 */
@Slf4j
@Service
public class AdminShopGovernanceServiceImpl implements AdminShopGovernanceService {
    private static final TypeReference<List<BusinessDayHoursDTO>> HOURS=new TypeReference<>() {};
    private final ShopMapper shops;
    private final MerchantAccountMapper accounts;
    private final MerchantApplicationMapper applications;
    private final ShopTypeMapper shopTypes;
    private final CityMapper cities;
    private final AdminShopGovernanceTransaction transaction;
    private final MerchantAuthService merchantAuth;
    private final ApplicationReviewAuditGateway audit;
    private final IdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json=JsonMapper.builder().build();

    public AdminShopGovernanceServiceImpl(ShopMapper shops,MerchantAccountMapper accounts,
            MerchantApplicationMapper applications,ShopTypeMapper shopTypes,CityMapper cities,
            AdminShopGovernanceTransaction transaction,MerchantAuthService merchantAuth,
            ApplicationReviewAuditGateway audit,IdentityClient identity,HttpServletRequest request) {
        this.shops=shops;this.accounts=accounts;this.applications=applications;this.shopTypes=shopTypes;
        this.cities=cities;this.transaction=transaction;this.merchantAuth=merchantAuth;this.audit=audit;
        this.identity=identity;this.request=request;
    }

    /** {@inheritDoc} */
    @Override public PageResult<AdminShopListItemVO> list(AdminAuthority authority,ShopStatus status,
            String cityCode,Long shopTypeId,String keyword,int page,int size) {
        requireAuthority(authority);
        String cleanCity=clean(cityCode),cleanKeyword=clean(keyword),statusName=status==null?null:status.name();
        long total=shops.countForAdmin(statusName,cleanCity,shopTypeId,cleanKeyword);
        if(total==0) return new PageResult<>(List.of(),page,size,0);
        long offset=(long)(page-1)*size;
        if(offset>=total) return new PageResult<>(List.of(),page,size,total);
        List<Shop> records=shops.selectForAdmin(statusName,cleanCity,shopTypeId,cleanKeyword,offset,size);
        ShopViewContext context=context(records);
        return new PageResult<>(records.stream().map(value->listItem(value,context)).toList(),page,size,total);
    }

    /** {@inheritDoc} */
    @Override public AdminShopDetailVO get(AdminAuthority authority,String shopId) {
        requireAuthority(authority);
        return detail(requireShop(IdUtils.parse(shopId,"shopId")));
    }

    /** {@inheritDoc} */
    @Override public AdminShopGovernanceResultVO suspend(AdminAuthority authority,String shopId,String key,
            ShopGovernanceDTO command) {
        return govern(authority,shopId,key,command,ShopGovernanceCommandType.SUSPENSION);
    }

    /** {@inheritDoc} */
    @Override public AdminShopGovernanceResultVO activate(AdminAuthority authority,String shopId,String key,
            ShopGovernanceDTO command) {
        return govern(authority,shopId,key,command,ShopGovernanceCommandType.ACTIVATION);
    }

    private AdminShopGovernanceResultVO govern(AdminAuthority authority,String shopId,String key,
            ShopGovernanceDTO command,ShopGovernanceCommandType type) {
        requireAuthority(authority);
        Long id=IdUtils.parse(shopId,"shopId"),adminId=parseAdmin(authority.id());
        String reason=requireReason(command.reason());
        String fingerprint=sha256(type.name()+"\n"+id+"\n"+command.version()+"\n"+reason);
        var committed=transaction.govern(id,key,fingerprint,command.version(),reason,adminId,type,
            AdminAuthorityService.context(request).requestId());
        merchantAuth.invalidateAllSessions(committed.accountIds());
        String action=type==ShopGovernanceCommandType.SUSPENSION?"SHOP_SUSPENDED":"SHOP_ACTIVATED";
        audit.recordShopGovernance(authority.id(),shopId,action,key,
            auditReason(key,command.version(),command.version()+1,reason,committed.affectedAccountCount()));
        String adminName=adminName(adminId);
        log.info("[门店治理] 状态变更完成，shopId={}，command={}，affectedAccounts={}，adminId={}，replay={}",
            id,type,committed.affectedAccountCount(),adminId,committed.replay());
        return result(committed.shop(),reason,committed.affectedAccountCount(),adminName);
    }

    private AdminShopListItemVO listItem(Shop shop,ShopViewContext context) {
        List<MerchantAccount> values=context.accountsByShop().getOrDefault(shop.getId(),List.of());
        MerchantAccount tenant=tenant(values);ShopType type=context.types().get(shop.getTypeId());
        City city=context.cities().get(shop.getCityCode());ShopStatus status=ShopStatus.valueOf(shop.getStatus());
        return new AdminShopListItemVO(IdUtils.format(shop.getId()),shop.getName(),status,status.label(),
            IdUtils.format(shop.getTypeId()),type==null?null:categoryPath(type,context.types()),shop.getCityCode(),
            city==null?null:city.getName(),tenant==null?null:tenant.getNickname(),
            tenant==null?null:maskPhone(tenant.getPhone()),values.size(),count(values,MerchantAccountStatus.ACTIVE),
            count(values,MerchantAccountStatus.DISABLED),shop.getActivatedAt(),shop.getSuspendedAt(),
            shop.getSuspensionReason(),shop.getUpdateTime(),shop.getVersion());
    }

    private AdminShopDetailVO detail(Shop shop) {
        MerchantApplication source=shop.getSourceApplicationId()==null?null:applications.selectById(shop.getSourceApplicationId());
        List<MerchantAccount> values=accounts.selectList(new QueryWrapper<MerchantAccount>()
            .eq("shop_id",shop.getId()).orderByAsc("id"));
        MerchantAccount tenant=tenant(values);ShopType type=shopTypes.selectById(shop.getTypeId());
        City city=cities.selectOne(new QueryWrapper<City>().eq("code",shop.getCityCode()).last("LIMIT 1"));
        ShopStatus status=ShopStatus.valueOf(shop.getStatus());
        MerchantAccountStatus tenantStatus=tenant==null?null:MerchantAccountStatus.valueOf(tenant.getStatus());
        ShopGovernanceCommandType command=StringUtils.hasText(shop.getStatusCommandType())
            ?ShopGovernanceCommandType.valueOf(shop.getStatusCommandType()):null;
        return new AdminShopDetailVO(IdUtils.format(shop.getId()),shop.getName(),status,status.label(),
            IdUtils.format(shop.getSourceApplicationId()),IdUtils.format(shop.getTypeId()),
            type==null?null:categoryPath(type),shop.getCityCode(),city==null?null:city.getName(),
            source==null?shop.getArea():source.getDistrict(),shop.getAddress(),shop.getX(),shop.getY(),
            hours(shop.getBusinessHoursJson()),tenant==null?null:IdUtils.format(tenant.getId()),
            tenant==null?null:tenant.getNickname(),tenant==null?null:maskPhone(tenant.getPhone()),tenantStatus,
            tenantStatus==null?null:tenantStatus.label(),values.size(),count(values,MerchantAccountStatus.ACTIVE),
            count(values,MerchantAccountStatus.DISABLED),shop.getActivatedAt(),shop.getSuspendedAt(),
            shop.getSuspensionReason(),IdUtils.format(shop.getStatusChangedByAdminId()),
            adminName(shop.getStatusChangedByAdminId()),command,command==null?null:command.label(),
            shop.getUpdateTime(),shop.getVersion());
    }

    private AdminShopGovernanceResultVO result(Shop shop,String reason,int affected,String adminName) {
        ShopStatus status=ShopStatus.valueOf(shop.getStatus());
        return new AdminShopGovernanceResultVO(IdUtils.format(shop.getId()),status,status.label(),shop.getVersion(),
            reason,IdUtils.format(shop.getStatusChangedByAdminId()),adminName,shop.getUpdateTime(),affected);
    }

    private ShopViewContext context(List<Shop> records) {
        if(records.isEmpty()) return new ShopViewContext(Map.of(),Map.of(),Map.of());
        Set<Long> shopIds=records.stream().map(Shop::getId).collect(Collectors.toSet());
        List<MerchantAccount> accountList=accounts.selectList(new QueryWrapper<MerchantAccount>()
            .in("shop_id",shopIds).orderByAsc("shop_id","id"));
        Map<Long,List<MerchantAccount>> grouped=accountList.stream().collect(Collectors.groupingBy(
            MerchantAccount::getShopId,LinkedHashMap::new,Collectors.toList()));
        Set<Long> typeIds=records.stream().map(Shop::getTypeId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long,ShopType> types=typeIds.isEmpty()?new HashMap<>():shopTypes.selectBatchIds(typeIds).stream()
            .collect(Collectors.toMap(ShopType::getId,Function.identity(),(left,right)->left,HashMap::new));
        Set<Long> parentIds=types.values().stream().map(ShopType::getParentId).filter(Objects::nonNull).collect(Collectors.toSet());
        if(!parentIds.isEmpty()) shopTypes.selectBatchIds(parentIds).forEach(value->types.put(value.getId(),value));
        Set<String> cityCodes=records.stream().map(Shop::getCityCode).filter(StringUtils::hasText).collect(Collectors.toSet());
        Map<String,City> cityMap=cityCodes.isEmpty()?Map.of():cities.selectList(new QueryWrapper<City>().in("code",cityCodes))
            .stream().collect(Collectors.toMap(City::getCode,Function.identity()));
        return new ShopViewContext(grouped,types,cityMap);
    }

    private String adminName(Long adminId) {
        if(adminId==null) return null;
        var context=AdminAuthorityService.context(request);
        try { return identity.adminSummary(adminId.toString(),context.requestId(),context.traceparent()).displayName(); }
        catch(FeignException exception) {
            String code="";
            try { code=json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch(RuntimeException ignored) { }
            if(exception.status()==404&&code.equals("ADMIN_NOT_FOUND")) return null;
            log.warn("[门店治理] identity摘要调用失败，status={}",exception.status());
            throw new BusinessException(503,"ADMIN_SUMMARY_SERVICE_UNAVAILABLE","管理员摘要服务暂不可用");
        }
    }

    private List<BusinessDayHoursDTO> hours(String value) {
        if(!StringUtils.hasText(value)) return List.of();
        try { return json.readValue(value,HOURS); }
        catch(RuntimeException exception) { throw new IllegalStateException("商户结构化字段损坏",exception); }
    }
    private Shop requireShop(Long id) {
        Shop value=shops.selectById(id);
        if(value==null) throw BusinessException.notFound("SHOP_NOT_FOUND","门店不存在");
        return value;
    }
    private void requireAuthority(AdminAuthority authority) {
        if(authority==null||!authority.permissions().contains("SHOP_GOVERN"))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN","当前管理员无权执行该操作");
    }
    private String requireReason(String value) {
        String result=clean(value);
        if(result==null||result.length()>500)
            throw BusinessException.badRequest("INVALID_ARGUMENT","原因长度必须为1至500字");
        return result;
    }
    private Long parseAdmin(String value) {
        try { return Long.parseLong(value); }
        catch(NumberFormatException exception) { throw new IllegalStateException("identity返回了非法管理员ID",exception); }
    }
    private String auditReason(String key,int before,int after,String reason,int affected) {
        return "idempotencyKey="+key+";version="+before+"->"+after+";affectedAccounts="+affected+";reason="+reason;
    }
    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private String clean(String value) { return StringUtils.hasText(value)?value.trim():null; }
    private String maskPhone(String value) {
        if(!StringUtils.hasText(value)) return null;
        if(value.length()<7) return "***";
        return value.substring(0,3)+"****"+value.substring(value.length()-4);
    }
    private MerchantAccount tenant(List<MerchantAccount> values) {
        return values.stream().filter(value->MerchantRole.TENANT.name().equals(value.getRole())).findFirst().orElse(null);
    }
    private long count(List<MerchantAccount> values,MerchantAccountStatus status) {
        return values.stream().filter(value->status.name().equals(value.getStatus())).count();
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
    private record ShopViewContext(Map<Long,List<MerchantAccount>> accountsByShop,
        Map<Long,ShopType> types,Map<String,City> cities) {}
}
