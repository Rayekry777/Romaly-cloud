package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 有限批量只读查询；同一核销只允许出现一次，用户券可以跨多次核销复用。 */
@Schema(description = "核销资金上下文批量查询")
public record RedemptionFinancialContextQuery(
        @NotNull @Size(min = 1,max = 100) @Valid
        @ArraySchema(arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED),
                schema = @Schema(implementation = RedemptionFinancialReference.class),minItems = 1,maxItems = 100)
        List<@NotNull @Valid RedemptionFinancialReference> items) {
    public RedemptionFinancialContextQuery { items = items == null ? null : List.copyOf(items); }
}
