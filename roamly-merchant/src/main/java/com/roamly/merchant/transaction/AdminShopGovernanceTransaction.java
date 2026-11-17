package com.roamly.merchant.transaction;

import com.roamly.merchant.event.MerchantRealtimeEventStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.MerchantAccountDisabledSource;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在merchant自有数据库中原子推进门店及选择性账号状态。 */
@Service
public class AdminShopGovernanceTransaction {
    private final ShopMapper shops;
    private final MerchantAccountMapper accounts;
    private final MerchantRealtimeEventStore realtimeEvents;
    private final MerchantDiscoveryEventStore discoveryEvents;
    public AdminShopGovernanceTransaction(ShopMapper shops,MerchantAccountMapper accounts,
            MerchantRealtimeEventStore realtimeEvents,MerchantDiscoveryEventStore discoveryEvents) {
        this.shops=shops;this.accounts=accounts;this.realtimeEvents=realtimeEvents;
        this.discoveryEvents=discoveryEvents;
    }

    /** 锁定门店和受影响账号，提交停用或恢复事实；精确重放不重复修改。 */
    @Transactional
    public GovernanceCommit govern(Long shopId,String key,String fingerprint,int expectedVersion,
            String reason,Long adminId,ShopGovernanceCommandType command,String traceId) {
        Shop shop=requireShopForUpdate(shopId);
        GovernanceCommit replay=replay(shop,key,fingerprint,command);
        if(replay!=null) return replay;
        if(!Objects.equals(shop.getVersion(),expectedVersion))
            throw BusinessException.conflict("SHOP_VERSION_CONFLICT","门店已被其他操作修改，请重新加载");
        ShopStatus expected=command==ShopGovernanceCommandType.SUSPENSION?ShopStatus.ACTIVE:ShopStatus.SUSPENDED;
        ShopStatus target=command==ShopGovernanceCommandType.SUSPENSION?ShopStatus.SUSPENDED:ShopStatus.ACTIVE;
        if(!expected.name().equals(shop.getStatus()))
            throw BusinessException.conflict("SHOP_STATUS_CONFLICT","门店当前状态不允许执行该操作");
        List<MerchantAccount> governed=governedAccounts(shopId,command,true);
        LocalDateTime now=LocalDateTime.now();
        UpdateWrapper<Shop> update=new UpdateWrapper<Shop>().eq("id",shopId)
            .eq("status",expected.name()).eq("version",expectedVersion).set("status",target.name())
            .set("status_changed_by_admin_id",adminId).set("status_command_type",command.name())
            .set("status_idempotency_key",key).set("status_request_fingerprint",fingerprint)
            .setSql("version=version+1,discovery_version=discovery_version+1");
        if(command==ShopGovernanceCommandType.SUSPENSION)
            update.set("suspended_at",now).set("suspension_reason",reason);
        else update.set("suspended_at",null).set("suspension_reason",null);
        if(shops.update(null,update)!=1)
            throw BusinessException.conflict("SHOP_VERSION_CONFLICT","门店已被其他操作修改，请重新加载");
        int affected=updateAccounts(shopId,command,reason,now);
        if(affected!=governed.size())
            throw BusinessException.conflict("SHOP_STATUS_CONFLICT","门店账号状态已变化，请重新加载");
        Shop committed=requireShop(shopId);
        realtimeEvents.appendShopGovernance(committed,command,key,traceId);
        discoveryEvents.appendShopChanged(shopId,traceId);
        return new GovernanceCommit(committed,governed.stream().map(MerchantAccount::getId).toList(),affected,false);
    }

    private GovernanceCommit replay(Shop shop,String key,String fingerprint,ShopGovernanceCommandType command) {
        if(!key.equals(shop.getStatusIdempotencyKey())) return null;
        if(!fingerprint.equals(shop.getStatusRequestFingerprint())
                || !command.name().equals(shop.getStatusCommandType()))
            throw BusinessException.conflict("SHOP_GOVERNANCE_IDEMPOTENCY_CONFLICT","门店治理幂等键已用于不同请求");
        List<MerchantAccount> current=governedAccounts(shop.getId(),command,false);
        return new GovernanceCommit(shop,current.stream().map(MerchantAccount::getId).toList(),current.size(),true);
    }

    private List<MerchantAccount> governedAccounts(Long shopId,ShopGovernanceCommandType command,boolean lock) {
        if(lock) return command==ShopGovernanceCommandType.SUSPENSION
            ? accounts.selectByShopAndStatusForUpdate(shopId,MerchantAccountStatus.ACTIVE.name())
            : accounts.selectByShopStatusAndDisabledSourceForUpdate(shopId,MerchantAccountStatus.DISABLED.name(),
                MerchantAccountDisabledSource.SHOP_SUSPENSION.name());
        QueryWrapper<MerchantAccount> query=new QueryWrapper<MerchantAccount>().eq("shop_id",shopId);
        if(command==ShopGovernanceCommandType.SUSPENSION)
            query.eq("status",MerchantAccountStatus.DISABLED.name())
                .eq("disabled_source",MerchantAccountDisabledSource.SHOP_SUSPENSION.name());
        else query.eq("status",MerchantAccountStatus.ACTIVE.name());
        return accounts.selectList(query.orderByAsc("id"));
    }

    private int updateAccounts(Long shopId,ShopGovernanceCommandType command,String reason,LocalDateTime now) {
        UpdateWrapper<MerchantAccount> update=new UpdateWrapper<MerchantAccount>().eq("shop_id",shopId);
        if(command==ShopGovernanceCommandType.SUSPENSION) return accounts.update(null,update
            .eq("status",MerchantAccountStatus.ACTIVE.name()).set("status",MerchantAccountStatus.DISABLED.name())
            .set("disabled_source",MerchantAccountDisabledSource.SHOP_SUSPENSION.name())
            .set("disabled_reason",reason).set("disabled_at",now).setSql("version=version+1"));
        return accounts.update(null,update.eq("status",MerchantAccountStatus.DISABLED.name())
            .eq("disabled_source",MerchantAccountDisabledSource.SHOP_SUSPENSION.name())
            .set("status",MerchantAccountStatus.ACTIVE.name()).set("disabled_source",null)
            .set("disabled_reason",null).set("disabled_at",null).setSql("version=version+1"));
    }

    private Shop requireShopForUpdate(Long id) {
        Shop value=shops.selectByIdForUpdate(id);
        if(value==null) throw BusinessException.notFound("SHOP_NOT_FOUND","门店不存在");
        return value;
    }
    private Shop requireShop(Long id) {
        Shop value=shops.selectById(id);
        if(value==null) throw BusinessException.notFound("SHOP_NOT_FOUND","门店不存在");
        return value;
    }

    /** 已提交门店事实和提交后副作用所需账号集合。 */
    public record GovernanceCommit(Shop shop,List<Long> accountIds,int affectedAccountCount,boolean replay) {
        public GovernanceCommit { accountIds=List.copyOf(accountIds); }
    }
}
