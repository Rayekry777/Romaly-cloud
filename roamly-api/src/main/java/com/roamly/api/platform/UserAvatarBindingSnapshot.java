package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** platform不可变操作回执；取消先于prepare时路径为空，其余阶段必须有目标路径。 */
@Schema(description="消费者头像绑定回执")
public record UserAvatarBindingSnapshot(String operationId,String ownerUserId,String state,
        String mediaId,String storagePath,String previousMediaId) {}
