package com.roamly.identity.vo;

import com.roamly.identity.enums.UserGender;
import io.swagger.v3.oas.annotations.media.Schema;

/** 匿名可见的七字段主页，不包含联系方式、生日、城市或安全字段。 */
@Schema(description="公开用户主页")
public record PublicUserProfileVO(@Schema(type="string") String id,String nickName,String icon,
        UserGender gender,long followee,long fans,long postCount) {}
