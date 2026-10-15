package com.roamly.trade;

import com.roamly.api.trade.ConsumptionEligibility;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 仅向受信merchant服务提供真实核销资格。 */
@Validated
@RestController
@RequestMapping("/internal/v1/consumption-eligibility")
@SecurityRequirement(name="ServiceIdentity")
@Tag(name="内部消费认证")
public class InternalConsumptionEligibilityController {
    private final ConsumptionEligibilityService service;
    public InternalConsumptionEligibilityController(ConsumptionEligibilityService service) { this.service=service; }

    /** 查询用户在门店的最近真实核销凭证。 */
    @GetMapping("/users/{userId}/shops/{shopId}")
    @Operation(summary="查询消费认证资格",operationId="getConsumptionEligibility")
    public ConsumptionEligibility query(
            @Parameter(description="消费者ID") @PathVariable @Positive Long userId,
            @Parameter(description="门店ID") @PathVariable @Positive Long shopId) {
        return service.query(userId,shopId);
    }
}
