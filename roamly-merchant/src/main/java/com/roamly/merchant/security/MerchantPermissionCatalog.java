package com.roamly.merchant.security;

import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantRole;
import java.util.List;

/** 商户固定角色与账号状态对应的权限目录。 */
public final class MerchantPermissionCatalog {
    /** 查看商户本人资料。 */
    public static final String PROFILE_READ = "merchant:profile:read";
    /** 填写和提交商户入驻资料。 */
    static final String ONBOARDING_WRITE = "merchant:onboarding:write";
    /** 查看已绑定门店。 */
    public static final String SHOP_READ = "merchant:shop:read";
    /** 管理已绑定门店。 */
    static final String SHOP_MANAGE = "merchant:shop:manage";
    /** 管理团购券。 */
    static final String VOUCHER_MANAGE = "merchant:voucher:manage";
    /** 查看门店订单。 */
    public static final String ORDER_READ = "merchant:order:read";
    /** 执行和管理核销。 */
    static final String REDEMPTION_MANAGE = "merchant:redemption:manage";
    /** 管理门店员工。 */
    public static final String STAFF_MANAGE = "merchant:staff:manage";
    /** 查看经营与结算数据。 */
    public static final String FINANCE_READ = "merchant:finance:read";
    /** 查看和发起门店售后申请。 */
    public static final String AFTER_SALES_READ = "merchant:after-sales:read";
    public static final String AFTER_SALES_CREATE = "merchant:after-sales:create";

    private MerchantPermissionCatalog() {}

    /** 根据固定角色和当前账号状态返回可授予的权限。 */
    public static List<String> permissionsFor(MerchantRole role, MerchantAccountStatus status) {
        if (role == MerchantRole.VISITOR
                && (status == MerchantAccountStatus.NOT_APPLIED || status == MerchantAccountStatus.REJECTED)) {
            return List.of(PROFILE_READ, ONBOARDING_WRITE);
        }
        if (status != MerchantAccountStatus.ACTIVE) return List.of(PROFILE_READ);
        return switch (role) {
            case TENANT -> List.of(
                    PROFILE_READ,
                    SHOP_MANAGE,
                    VOUCHER_MANAGE,
                    ORDER_READ,
                    REDEMPTION_MANAGE,
                    AFTER_SALES_READ, AFTER_SALES_CREATE,
                    STAFF_MANAGE,
                    FINANCE_READ);
            case MANAGER -> List.of(
                PROFILE_READ, SHOP_READ, VOUCHER_MANAGE, ORDER_READ, REDEMPTION_MANAGE,
                AFTER_SALES_READ, AFTER_SALES_CREATE, FINANCE_READ);
            case VERIFIER -> List.of(PROFILE_READ, REDEMPTION_MANAGE);
            case VISITOR -> List.of(PROFILE_READ);
        };
    }
}
