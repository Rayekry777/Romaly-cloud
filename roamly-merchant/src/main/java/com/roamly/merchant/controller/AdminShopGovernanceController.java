package com.roamly.merchant.controller;

import com.roamly.merchant.dto.ShopGovernanceDTO;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.merchant.result.ErrorResult;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.AdminShopGovernanceService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.AdminShopDetailVO;
import com.roamly.merchant.vo.AdminShopGovernanceResultVO;
import com.roamly.merchant.vo.AdminShopListItemVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.merchant.security.AdminAuthorityService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 管理端门店查询、停用和恢复接口。 */
@Validated
@RestController
@RequestMapping("/v1/admin/shops")
@SecurityRequirement(name="BearerAuth")
@Tag(name="管理端门店治理")
public class AdminShopGovernanceController {
    private final AdminShopGovernanceService service;
    private final HttpServletRequest request;
    public AdminShopGovernanceController(AdminShopGovernanceService service,HttpServletRequest request) {
        this.service=service;this.request=request;
    }

    /** 按单体筛选、排序及脱敏规则分页查询门店。 */
    @GetMapping
    @Operation(summary="分页查询治理门店",operationId="listAdminShops")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="查询成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无门店治理权限",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<PageResult<AdminShopListItemVO>> list(@RequestParam(required=false) ShopStatus status,
            @RequestParam(required=false) String cityCode,
            @Parameter(description="字符串门店类目 ID") @RequestParam(required=false) String shopTypeId,
            @RequestParam(required=false) String keyword,
            @RequestParam(defaultValue="1") @Min(1) int page,
            @RequestParam(defaultValue="20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(authority(),status,cityCode,parseOptionalId(shopTypeId,"shopTypeId"),
            keyword,page,size));
    }

    /** 查询门店来源、租户、账号计数和最近治理事实。 */
    @GetMapping("/{shopId}")
    @Operation(summary="查询门店治理详情",operationId="getAdminShop")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="查询成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无门店治理权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="门店不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<AdminShopDetailVO> get(@PathVariable String shopId) {
        return Result.ok(service.get(authority(),shopId));
    }

    /** 幂等停用门店并注销受影响账号会话。 */
    @PostMapping("/{shopId}/suspension")
    @Operation(summary="停用门店",operationId="suspendAdminShop")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="停用成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无门店治理权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="门店不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="409",description="状态、版本或幂等冲突",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<AdminShopGovernanceResultVO> suspend(@PathVariable String shopId,
            @Parameter(description="8至128位治理幂等键",required=true)
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp="[A-Za-z0-9._:-]{8,128}",message="Idempotency-Key 格式无效") String key,
            @Valid @RequestBody ShopGovernanceDTO command) {
        return Result.ok(service.suspend(authority(),shopId,key,command));
    }

    /** 幂等恢复门店并只恢复门店联动停用账号。 */
    @PostMapping("/{shopId}/activation")
    @Operation(summary="恢复门店营业",operationId="activateAdminShop")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="恢复成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无门店治理权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="门店不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="409",description="状态、版本或幂等冲突",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<AdminShopGovernanceResultVO> activate(@PathVariable String shopId,
            @Parameter(description="8至128位治理幂等键",required=true)
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp="[A-Za-z0-9._:-]{8,128}",message="Idempotency-Key 格式无效") String key,
            @Valid @RequestBody ShopGovernanceDTO command) {
        return Result.ok(service.activate(authority(),shopId,key,command));
    }

    private AdminAuthority authority() {
        return (AdminAuthority)request.getAttribute(AdminAuthorityService.ATTRIBUTE);
    }
    private Long parseOptionalId(String value,String field) {
        return StringUtils.hasText(value)?IdUtils.parse(value,field):null;
    }
}
