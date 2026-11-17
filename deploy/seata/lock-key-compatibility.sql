-- Roamly uses composite ASCII business keys for command deduplication.
-- Seata stores the joined primary key in pk and uses it inside row_key.
ALTER TABLE `lock_table`
    MODIFY COLUMN `row_key` VARCHAR(1024) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY COLUMN `pk` VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL;
