CREATE TABLE IF NOT EXISTS storage_check (
    asset_ref varchar(48) NOT NULL PRIMARY KEY,
    version_hash char(64) NOT NULL,
    verdict varchar(32) NOT NULL,
    checked_at datetime(3) NOT NULL,
    INDEX idx_storage_checked (checked_at)
) COMMENT='最近一次受管文件核验，不保存私有路径';

CREATE TABLE IF NOT EXISTS storage_job (
    id char(36) PRIMARY KEY,
    actor_id bigint NOT NULL,
    asset_ref varchar(48) NOT NULL,
    version_hash char(64) NOT NULL,
    reason varchar(150) NOT NULL,
    state varchar(24) NOT NULL,
    created_at datetime(3) NOT NULL,
    finished_at datetime(3) NULL,
    INDEX idx_storage_job_time (created_at)
) COMMENT='绑定操作者与对象版本的复查任务';
