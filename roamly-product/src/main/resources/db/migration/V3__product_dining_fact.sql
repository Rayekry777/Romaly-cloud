CREATE TABLE `product_dining_fact` (
  product_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  min_people SMALLINT UNSIGNED NULL,
  max_people SMALLINT UNSIGNED NULL,
  spice_level VARCHAR(16) NULL,
  serving_temperature VARCHAR(16) NULL,
  source VARCHAR(120) NOT NULL,
  verified_at TIMESTAMP NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
