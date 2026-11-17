package com.roamly.merchant.controller.internal;

import com.roamly.merchant.security.InternalServiceFilter;
import com.roamly.merchant.service.InternalPostPlacementService;

import com.roamly.merchant.result.ErrorResult;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.merchant.CityContentSnapshot;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** content专用的动态发布位置权威查询。 */
@Validated
@RestController
@Tag(name = "内部内容位置")
@SecurityRequirement(name = "ServiceIdentity")
public class InternalContentPlacementController {
    private final InternalPostPlacementService service;

    public InternalContentPlacementController(InternalPostPlacementService service) {
        this.service = service;
    }

    /** 解析普通动态的用户城市或坐标，以及探店动态的活动门店位置。 */
    @GetMapping(InternalServiceFilter.POST_PLACEMENT_PATH)
    @Operation(summary = "解析动态发布位置", operationId = "InternalContentPlacementController_resolve")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "位置快照", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "位置参数错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "地域配置错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public PostPlacementSnapshot resolve(
            @RequestParam boolean shopVisit,
            @RequestParam(required = false) @Size(max = 16) String userCityCode,
            @RequestParam(required = false) String shopId,
            @RequestParam(required = false) @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
            @RequestParam(required = false) @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
            @RequestParam(required = false) @Size(max = 128) String locationLabel) {
        return service.resolve(shopVisit, userCityCode, shopId, longitude, latitude, locationLabel);
    }

    /** 校验content列表筛选使用的城市仍然存在且启用。 */
    @GetMapping(InternalServiceFilter.CITY_CONTENT_PATH)
    @Operation(summary = "查询内容筛选城市", operationId = "InternalContentPlacementController_city")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "启用城市快照", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "城市不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public CityContentSnapshot city(
            @PathVariable @jakarta.validation.constraints.Pattern(regexp = "[0-9]{6}") String cityCode) {
        return service.requireEnabledCity(cityCode);
    }
}
