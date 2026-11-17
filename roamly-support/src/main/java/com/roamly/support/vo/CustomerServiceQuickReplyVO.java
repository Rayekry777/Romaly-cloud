package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 当前管理员可见的快捷回复模板。 */
@Schema(description = "客服快捷回复")
public record CustomerServiceQuickReplyVO(String id, String title, String content,
        String scope, String ownerAdminId, int sortOrder) {}
