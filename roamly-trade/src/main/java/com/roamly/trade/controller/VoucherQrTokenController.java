package com.roamly.trade.controller;

import com.roamly.trade.service.VoucherQrTokenService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherQrTokenVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 消费者固定券二维码公开接口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "用户券二维码")
public class VoucherQrTokenController {
    private final VoucherQrTokenService service;

    public VoucherQrTokenController(VoucherQrTokenService service) {
        this.service = service;
    }

    @PostMapping("/v1/users/me/vouchers/{voucherId}/qr-tokens")
    @Operation(summary = "获取固定券二维码", operationId = "issueVoucherQrToken")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "签发或读取成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "券ID无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "用户券不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "券状态或有效期不允许核销",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherQrTokenVO> issue(@PathVariable String voucherId) {
        return Result.ok(service.issue(IdUtils.parse(voucherId, "voucherId")));
    }
}
