package com.roamly.probe;

import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.*;

/** Exercises validation, Jackson 3 records, OpenAPI and Sa-Token without business state. */
@RestController
@RequestMapping("/compatibility")
@Tag(name="Compatibility probe")
public class ProbeController {
    @PostMapping("/validation")
    @Operation(operationId="compatibilityValidate", summary="Validate Boot 4 request conversion")
    @SecurityRequirements
    public ProbeRequest validate(@Valid @RequestBody ProbeRequest request) { return request; }

    @GetMapping("/private")
    @Operation(operationId="compatibilityPrivate", summary="Verify opaque Bearer rejection")
    @SecurityRequirement(name="BearerAuth")
    public String privateEndpoint() { StpUtil.checkLogin(); return "authenticated"; }

    @Schema(name="ProbeRequest")
    public record ProbeRequest(@NotBlank @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String id,
                               @Min(1) @Schema(minimum="1") int quantity) {}
}
