package com.roamly.trade.controller;

import com.roamly.trade.service.RedemptionNoteService;

import com.roamly.trade.dto.RedemptionNoteUpdateDTO;
import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherRedemptionVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 商户只更新本店核销备注，不改变履约、资金或其他历史快照。 */
@RestController
@Slf4j
@Tag(name = "商户核销")
@SecurityRequirement(name = "BearerAuth")
public class MerchantRedemptionNoteController {
    private final RedemptionNoteService notes;

    public MerchantRedemptionNoteController(RedemptionNoteService notes) { this.notes = notes; }

    /** 空白备注清空；成功返回原有31字段核销详情。 */
    @PutMapping("/v1/merchant/redemptions/{id}/note")
    @Operation(summary = "更新核销商家备注", operationId = "updateMerchantRedemptionNote")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "核销备注已更新", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "ID、JSON或备注长度无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "账号或门店经营状态拒绝", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "核销不存在或不属于本店", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商户绑定门店缺失", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或资金权威服务不可用，备注未更新", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<VoucherRedemptionVO> update(
            @Parameter(description = "核销ID", required = true) @PathVariable String id,
            @Valid @RequestBody RedemptionNoteUpdateDTO body) {
        Long redemptionId = IdUtils.parse(id, "redemptionId");
        log.info("[核销备注] 更新商家备注，redemptionId={}", redemptionId);
        return Result.ok(notes.update(redemptionId, body));
    }
}
