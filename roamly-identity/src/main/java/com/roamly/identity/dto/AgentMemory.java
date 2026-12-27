package com.roamly.identity.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

import java.util.List;

/** 记忆接口仅接受预定义值和引用，用户 ID 总是从登录态解析。 */
public final class AgentMemory {
    private AgentMemory() {}

    @Schema(name = "AgentMemoryItem")
    public record Item(
            @Schema(description = "稳定的偏好键") String id,
            @Schema(description = "偏好名称") String label,
            @Schema(description = "当前值") String value,
            @Schema(description = "可编辑的白名单值") List<String> options,
            @Schema(description = "产生原因") String source,
            @Schema(description = "ISO 时间") String updatedAt,
            @Schema(description = "记忆版本") long version) {
        public Item {
            options = List.copyOf(options);
        }
    }

    @Schema(name = "AgentMemoryView")
    public record View(long version, boolean learningEnabled, List<Item> items) {
        public View {
            items = List.copyOf(items);
        }
    }

    @Schema(name = "AgentFavoriteShops")
    public record Favorites(List<String> shopIds) {
        public Favorites {
            shopIds = List.copyOf(shopIds);
        }
    }

    // 不接受多余的用户标识或客户端自报的分值、类别与交易状态。
    private interface ClientFields {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        default void rejectExtra(String field, Object value) {
            throw new IllegalArgumentException("Unknown assistant input field");
        }
    }

    @Schema(name = "AgentMemoryEdit")
    public record Edit(
            @NotNull @PositiveOrZero Long version, @NotBlank @Size(max = 32) String value)
            implements ClientFields {}

    @Schema(name = "AgentMemorySettings")
    public record Settings(@NotNull @PositiveOrZero Long version, @NotNull Boolean learningEnabled)
            implements ClientFields {}

    @Schema(name = "AgentViewSignal")
    public record Signal(
            @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") @Schema(description = "一次主动浏览的稳定事件号")
                    String eventId,
            @NotNull @Pattern(regexp = "SHOP|PRODUCT") String targetType,
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String targetId)
            implements ClientFields {}

    @Schema(name = "AgentSignalResult")
    public record Receipt(boolean accepted) {}
}
