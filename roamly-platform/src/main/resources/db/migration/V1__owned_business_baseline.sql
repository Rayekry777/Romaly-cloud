-- Business structure from monolith 61530c8. No seed data, DROP or cross-database SQL.
-- Each service must execute this migration using its own database account.

CREATE TABLE `operation_audit_log` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '审计记录ID',
  `actor_type` varchar(16) NOT NULL COMMENT '操作者类型：ADMIN管理员、MERCHANT商户、SYSTEM系统',
  `actor_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '操作者ID',
  `action` varchar(64) NOT NULL COMMENT '稳定操作编码',
  `object_type` varchar(32) NOT NULL COMMENT '操作对象类型',
  `object_id` varchar(64) NULL DEFAULT NULL COMMENT '操作对象业务ID或脱敏摘要',
  `result` varchar(16) NOT NULL COMMENT '结果：SUCCEEDED成功、FAILED失败',
  `reason` varchar(500) NULL DEFAULT NULL COMMENT '安全的结果说明，不包含密码或Token',
  `trace_id` varchar(64) NULL DEFAULT NULL COMMENT '请求追踪ID',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  INDEX `idx_audit_actor_time` (`actor_type`, `actor_id`, `create_time`, `id`),
  INDEX `idx_audit_object_time` (`object_type`, `object_id`, `create_time`, `id`),
  INDEX `idx_audit_action_time` (`action`, `create_time`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='敏感操作审计日志';

CREATE TABLE `media_asset` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `owner_user_id` bigint UNSIGNED NOT NULL COMMENT '上传用户ID，逻辑关联user.id',
  `storage_path` varchar(512) NOT NULL COMMENT '唯一相对存储路径',
  `mime_type` varchar(64) NOT NULL COMMENT '实际图片MIME类型',
  `file_size` bigint UNSIGNED NOT NULL COMMENT '文件字节数',
  `width` int UNSIGNED NOT NULL COMMENT '图片像素宽度',
  `height` int UNSIGNED NOT NULL COMMENT '图片像素高度',
  `status` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '状态：0临时，1已绑定，2已删除',
  `bound_type` tinyint UNSIGNED NULL DEFAULT NULL COMMENT '绑定类型：1动态，2商户点评，3用户头像',
  `bound_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '绑定业务ID',
  `expire_time` timestamp NULL DEFAULT NULL COMMENT '临时资产过期时间',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_media_storage_path` (`storage_path`) USING BTREE,
  INDEX `idx_media_status_expire` (`status`, `expire_time`, `id`) USING BTREE,
  INDEX `idx_media_owner_status` (`owner_user_id`, `status`, `id`) USING BTREE,
  INDEX `idx_media_bound` (`bound_type`, `bound_id`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '媒体资产' ROW_FORMAT = Dynamic;

CREATE TABLE `business_media_asset` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '经营媒体ID',
  `uploader_merchant_account_id` bigint UNSIGNED NOT NULL COMMENT '上传商户账号ID',
  `purpose` varchar(24) NOT NULL COMMENT '用途：LICENSE营业执照、GALLERY经营图片、VOUCHER_COVER券封面、VOUCHER_DETAIL券详情图、MERCHANT_AVATAR商户头像',
  `status` varchar(16) NOT NULL DEFAULT 'TEMPORARY' COMMENT '状态：TEMPORARY临时、BOUND已绑定、DELETED已删除',
  `bucket_name` varchar(128) NOT NULL COMMENT '对象存储桶',
  `object_key` varchar(512) NOT NULL COMMENT '服务端生成的私有对象键',
  `original_filename` varchar(255) NOT NULL COMMENT '原始文件名',
  `mime_type` varchar(64) NOT NULL COMMENT '实际图片MIME',
  `byte_size` bigint UNSIGNED NOT NULL COMMENT '字节数',
  `width` int UNSIGNED NOT NULL COMMENT '像素宽度',
  `height` int UNSIGNED NOT NULL COMMENT '像素高度',
  `owner_type` varchar(32) NULL DEFAULT NULL COMMENT '业务归属类型：MERCHANT_APPLICATION入驻申请、VOUCHER_PRODUCT团购券、MERCHANT_ACCOUNT商户账号',
  `owner_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '业务归属ID',
  `sort_order` tinyint UNSIGNED NULL DEFAULT NULL COMMENT '业务内排序，从0开始',
  `bound_at` timestamp NULL DEFAULT NULL COMMENT '绑定时间',
  `expires_at` timestamp NULL DEFAULT NULL COMMENT '临时媒体过期时间',
  `deleted_at` timestamp NULL DEFAULT NULL COMMENT '删除时间',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_business_media_object_key` (`object_key`),
  INDEX `idx_business_media_uploader_status_expiry` (`uploader_merchant_account_id`,`status`,`expires_at`,`id`),
  INDEX `idx_business_media_owner` (`owner_type`,`owner_id`,`purpose`,`sort_order`,`id`),
  CONSTRAINT `chk_business_media_purpose` CHECK (`purpose` IN ('LICENSE','GALLERY','VOUCHER_COVER','VOUCHER_DETAIL','MERCHANT_AVATAR')),
  CONSTRAINT `chk_business_media_status` CHECK (`status` IN ('TEMPORARY','BOUND','DELETED')),
  CONSTRAINT `chk_business_media_owner` CHECK ((`status`='TEMPORARY' AND `owner_type` IS NULL AND `owner_id` IS NULL) OR (`status`='BOUND' AND `owner_type` IS NOT NULL AND `owner_id` IS NOT NULL) OR `status`='DELETED')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='经营与团购私有媒体';

