package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 与单体一致的客服消息游标页。 */
@Schema(description = "客服消息游标页")
public record CustomerServiceMessagePageVO(
        List<CustomerServiceMessageVO> items,
        String oldestMessageId,
        String newestMessageId,
        boolean hasMore) {
    public CustomerServiceMessagePageVO {
        items = List.copyOf(items);
    }
}
