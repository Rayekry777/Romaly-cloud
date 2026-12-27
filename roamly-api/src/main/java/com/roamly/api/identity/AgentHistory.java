package com.roamly.api.identity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.List;

/** 持久对话的公开视图及仅供已认证助手使用的读写协议。 */
public final class AgentHistory {
    private AgentHistory() {}

    public static final String KEY = "[A-Za-z0-9_-]{1,64}";
    public static final String CITY = "[A-Za-z0-9_-]{1,32}";

    private interface ClientFields {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        default void rejectExtra(String name, Object value) {
            throw new IllegalArgumentException("Unexpected conversation field");
        }
    }

    @Schema(name = "CreateAgentConversation", description = "首次提问时创建，重试沿用本人请求编号")
    public record Create(
            @NotNull @Pattern(regexp = KEY) @Schema(pattern = KEY) String createRequestId,
            @NotNull @Pattern(regexp = CITY) @Schema(pattern = CITY) String cityCode) implements ClientFields {}

    @Schema(name = "RenameAgentConversation", description = "改名必须指定读取版本")
    public record Rename(
            @NotBlank @Size(max = 60) @Schema(maxLength = 60) String title,
            @NotNull @PositiveOrZero @Schema(minimum = "0") Long expectedRevision) implements ClientFields {}

    @Schema(name = "AgentConversation", description = "本人历史对话，时间均为 UTC ISO 8601")
    public record Conversation(
            @Schema(format = "uuid") String conversationId, String cityCode, String title,
            long revision, @Schema(format = "date-time") String createdAt,
            @Schema(format = "date-time") String updatedAt,
            @Schema(format = "date-time") String expiresAt, String activeTurnId) {}

    @Schema(name = "AgentConversationPage", description = "游标由上一次请求返回，空值表示末页")
    public record ConversationPage(List<Conversation> items, String nextCursor) {
        public ConversationPage { items = List.copyOf(items); }
    }

    @Schema(name = "AgentHistoryDisplayCard", description = "只读历史引用，不包含任何确认凭证。金额单位为分")
    public record DisplayCard(String kind, String id, String shopId, String title, String detail,
                              Long payAmount) {}

    @Schema(name = "AgentHistoryMessage", description = "同轮消息按 ordinal 升序排列")
    public record HistoryMessage(
            String messageId, String turnId,
            @Schema(allowableValues = {"USER", "ASSISTANT"}) String role, long ordinal,
            @Schema(allowableValues = {"GENERATING", "DONE", "FAILED", "STOPPED"}) String status,
            String text, List<DisplayCard> cards, @Schema(format = "date-time") String createdAt) {
        public HistoryMessage { cards = List.copyOf(cards); }
    }

    @Schema(name = "AgentMessagePage", description = "本人对话与本页消息。上翻使用 nextBefore")
    public record MessagePage(Conversation conversation, List<HistoryMessage> items, Long nextBefore) {
        public MessagePage { items = List.copyOf(items); }
    }

    // 显式声明每种响应，避免通用 Result<T> 在接口文档中折叠为同一空结构。
    @Schema(name = "AgentConversationResult")
    public record ConversationResult(String code, String message, Conversation data) {}

    @Schema(name = "AgentConversationPageResult")
    public record ConversationPageResult(String code, String message, ConversationPage data) {}

    @Schema(name = "AgentMessagePageResult")
    public record MessagePageResult(String code, String message, MessagePage data) {}

    @Schema(name = "AgentConversationDeletionResult")
    public record DeletionResult(String code, String message, boolean data) {}

    /** 只恢复筛选条件和已展示的业务引用，禁止复制原有会话授权。 */
    public record Filters(int people, int budget, boolean perHead, boolean mildOnly, int category,
                          String shopId, String productId) {}

    public record Content(String text, List<DisplayCard> cards, Filters filters) {
        public Content { cards = cards == null ? List.of() : List.copyOf(cards); }
    }

    public record Lookup(String conversationId, long revision, boolean includeContext) {}
    public record Snapshot(String cityCode, long revision, long generation,
                           Content latest, List<DisplayCard> shops) {
        public Snapshot { shops = shops == null ? List.of() : List.copyOf(shops); }
    }
    public record Start(String conversationId, long revision, String turnId,
                        String text, String supersedesTurnId) {}
    public record Accepted(long revision, long generation, boolean accepted) {}
    public record Progress(String conversationId, String turnId, long generation, long seq,
                           String status, Content content) {}
}
