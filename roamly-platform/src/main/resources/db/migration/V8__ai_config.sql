CREATE TABLE `ai_config_head` (
  `env_code` VARCHAR(16) NOT NULL COMMENT '服务端固定环境',
  `active_revision_id` BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 为受限基线',
  `draft_revision_id` BIGINT UNSIGNED NULL COMMENT '当前草稿版本',
  `lock_version` BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '编辑和发布共同的乐观锁',
  `policy_epoch` BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '包含回滚的单调策略代次',
  `updated_by` BIGINT UNSIGNED NULL COMMENT '最近操作者',
  `updated_at` TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`env_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='当前 AI 策略指针';

CREATE TABLE `ai_config_revision` (
  `id` BIGINT UNSIGNED NOT NULL COMMENT '环境内版本编号',
  `env_code` VARCHAR(16) NOT NULL,
  `revision_no` BIGINT UNSIGNED NOT NULL,
  `base_revision_id` BIGINT UNSIGNED NOT NULL,
  `source_revision_id` BIGINT UNSIGNED NULL COMMENT '发布源草稿或回滚源版本',
  `kind` VARCHAR(16) NOT NULL COMMENT 'DRAFT、RELEASE、ROLLBACK',
  `schema_version` SMALLINT UNSIGNED NOT NULL,
  `config_json` LONGTEXT NOT NULL COMMENT '规范化 UTF-8 配置，仅凭据引用',
  `checksum` CHAR(64) NOT NULL,
  `operator_id` BIGINT UNSIGNED NOT NULL,
  `reason` VARCHAR(200) NOT NULL,
  `request_id` CHAR(64) NOT NULL COMMENT '幂等键摘要',
  `request_hash` CHAR(64) NOT NULL COMMENT '操作者及请求内容摘要',
  `expected_instances` VARCHAR(2048) NOT NULL COMMENT '发布时冻结的目标实例清单',
  `created_at` TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`env_code`, `id`),
  UNIQUE KEY `uk_ai_revision_no` (`env_code`, `revision_no`),
  UNIQUE KEY `uk_ai_request` (`env_code`, `request_id`),
  KEY `idx_ai_revision_time` (`env_code`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='不可变 AI 配置版本';
