package com.roamly.merchant.service;

import com.roamly.merchant.dto.ShopGovernanceDTO;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.vo.AdminShopDetailVO;
import com.roamly.merchant.vo.AdminShopGovernanceResultVO;
import com.roamly.merchant.vo.AdminShopListItemVO;
import com.roamly.api.identity.AdminAuthority;

/** 管理端门店查询和状态治理能力。 */
public interface AdminShopGovernanceService {
    /** 按经营状态、地域、分类和关键词分页查询门店。 */
    PageResult<AdminShopListItemVO> list(AdminAuthority authority,ShopStatus status,String cityCode,
        Long shopTypeId,String keyword,int page,int size);
    /** 查询门店来源、租户、账号计数和最近治理事实。 */
    AdminShopDetailVO get(AdminAuthority authority,String shopId);
    /** 幂等停用门店并联动当前活动账号。 */
    AdminShopGovernanceResultVO suspend(AdminAuthority authority,String shopId,String key,ShopGovernanceDTO command);
    /** 幂等恢复门店并只恢复门店联动停用账号。 */
    AdminShopGovernanceResultVO activate(AdminAuthority authority,String shopId,String key,ShopGovernanceDTO command);
}
