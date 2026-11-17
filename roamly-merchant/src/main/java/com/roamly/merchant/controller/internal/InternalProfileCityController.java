package com.roamly.merchant.controller.internal;

import com.roamly.merchant.security.InternalProfileCityFilter;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.api.merchant.EnabledCitySnapshot;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;

/** identity内部城市偏好专用权威查询，不收窄原城市编码格式。 */
@RestController
@Tag(name="内部资料城市")
@SecurityRequirement(name="ServiceIdentity")
public class InternalProfileCityController {
    private final CityMapper cities;
    public InternalProfileCityController(CityMapper cities) { this.cities=cities; }
    /** 仅存在且启用的城市返回最小回执，其他情况保持CITY_NOT_FOUND。 */
    @GetMapping("/internal/v1/cities/{cityCode}/profile-availability")
    @Operation(summary="验证资料城市已启用",operationId="getProfileCityAvailability")
    @ApiResponses({@ApiResponse(responseCode="200",description="城市已启用",useReturnTypeSchema=true),
        @ApiResponse(responseCode="400",description="城市编码无效",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.merchant.result.ErrorResult.class))),@ApiResponse(responseCode="404",description="城市不存在或已停用",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.merchant.result.ErrorResult.class))),
        @ApiResponse(responseCode="401",description="服务身份无效或重放",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.merchant.result.ErrorResult.class))),@ApiResponse(responseCode="403",description="服务范围不允许",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.merchant.result.ErrorResult.class))),
        @ApiResponse(responseCode="503",description="城市查询或身份存储不可用",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.merchant.result.ErrorResult.class)))})
    public EnabledCitySnapshot read(@Parameter(description="1至16位城市编码",required=true)
            @PathVariable @Pattern(regexp="[A-Za-z0-9_-]{1,16}") String cityCode,
            @Parameter(hidden=true) @RequestAttribute(value=InternalProfileCityFilter.VERIFIED_PATH,required=false) String verifiedPath) {
        if (!("/internal/v1/cities/"+cityCode+"/profile-availability").equals(verifiedPath))
            throw new BusinessException(401,"INVALID_SERVICE_IDENTITY","内部服务请求未通过验证");
        try {
            if (cities.selectCount(new QueryWrapper<City>().eq("code",cityCode).eq("status",1))==0)
                throw BusinessException.notFound("CITY_NOT_FOUND","城市不存在或已停用");
            return new EnabledCitySnapshot(cityCode);
        } catch (org.springframework.dao.DataAccessException exception) {
            throw new BusinessException(503,"MERCHANT_CITY_SERVICE_UNAVAILABLE","城市服务暂不可用");
        }
    }
}
