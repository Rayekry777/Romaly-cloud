package com.ray.service;

import com.ray.dto.NicknameUpdateDTO;
import com.ray.dto.UserProfileUpdateDTO;
import com.ray.vo.CurrentUserProfileVO;

/** 消费者本人资料服务，只访问 identity 自有账号与资料表。 */
public interface UserProfileService {
    /** 查询当前消费者完整私有资料。 */
    CurrentUserProfileVO currentProfile();
    /** 更新当前消费者性别和生日。 */
    CurrentUserProfileVO updateProfile(UserProfileUpdateDTO request);
    /** 按上海自然日限制昵称修改次数。 */
    CurrentUserProfileVO updateNickname(NicknameUpdateDTO request);
}
