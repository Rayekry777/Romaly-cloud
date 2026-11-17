package com.roamly.merchant.service;

import com.roamly.merchant.dto.MerchantAvatarUpdateDTO;
import com.roamly.merchant.dto.MerchantNicknameUpdateDTO;
import com.roamly.merchant.dto.MerchantPasswordChangeDTO;
import com.roamly.merchant.dto.MerchantPhoneChangeDTO;
import com.roamly.merchant.dto.MerchantPhoneSmsCodeDTO;
import com.roamly.merchant.vo.MerchantAccountProfileVO;

/** 商户本人资料、头像和账号安全变更能力。 */
public interface MerchantAccountService {
    /** 查询当前商户账号资料。 */
    MerchantAccountProfileVO currentProfile();

    /** 修改当前商户昵称。 */
    MerchantAccountProfileVO updateNickname(MerchantNicknameUpdateDTO request);

    /** 通过platform权威媒体生命周期替换当前商户头像。 */
    MerchantAccountProfileVO updateAvatar(MerchantAvatarUpdateDTO request);

    /** 发送换绑手机号验证码。 */
    void sendPhoneChangeCode(MerchantPhoneSmsCodeDTO request);

    /** 校验密码和验证码后换绑手机号。 */
    void changePhone(MerchantPhoneChangeDTO request);

    /** 发送修改密码验证码。 */
    void sendPasswordChangeCode();

    /** 校验旧密码和验证码后修改密码。 */
    void changePassword(MerchantPasswordChangeDTO request);
}
