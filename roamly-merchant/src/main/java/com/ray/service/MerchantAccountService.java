package com.ray.service;

import com.ray.dto.MerchantNicknameUpdateDTO;
import com.ray.dto.MerchantPasswordChangeDTO;
import com.ray.dto.MerchantPhoneChangeDTO;
import com.ray.dto.MerchantPhoneSmsCodeDTO;
import com.ray.vo.MerchantAccountProfileVO;

/** 商户本人资料和账号安全变更能力。头像绑定由 platform 媒体权威命令接入后补充。 */
public interface MerchantAccountService {
    MerchantAccountProfileVO currentProfile();

    MerchantAccountProfileVO updateNickname(MerchantNicknameUpdateDTO request);

    void sendPhoneChangeCode(MerchantPhoneSmsCodeDTO request);

    void changePhone(MerchantPhoneChangeDTO request);

    void sendPasswordChangeCode();

    void changePassword(MerchantPasswordChangeDTO request);
}
