package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** platform写入客服对象后返回给support的不可变元数据。 */
@Schema(description = "客服私有对象快照")
public record SupportMediaObjectSnapshot(
        String objectKey, String bucketName, String originalFilename,
        String mimeType, long byteSize) {}
