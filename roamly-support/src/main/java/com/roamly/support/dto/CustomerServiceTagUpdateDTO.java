package com.roamly.support.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 完整替换工单标签集合，空集合表示移除全部标签。 */
@Schema(description = "替换工单标签")
public record CustomerServiceTagUpdateDTO(
        @NotNull @Size(max = 10) List<String> tagIds) {
    public CustomerServiceTagUpdateDTO {
        tagIds = tagIds == null ? null : List.copyOf(tagIds);
    }
}
