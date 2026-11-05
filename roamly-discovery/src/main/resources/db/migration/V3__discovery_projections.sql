-- Discovery owns display projections only. Source facts remain owned by merchant/product/trade.
CREATE TABLE shop_discovery_projection (
  shop_id BIGINT UNSIGNED NOT NULL,
  name VARCHAR(128) NOT NULL,
  type_id BIGINT UNSIGNED NOT NULL,
  category_id BIGINT UNSIGNED NOT NULL,
  category_name VARCHAR(64) NOT NULL,
  type_name VARCHAR(64) NOT NULL,
  city_code VARCHAR(16) NOT NULL,
  district_code VARCHAR(16) NULL,
  images VARCHAR(1024) NOT NULL DEFAULT '',
  area VARCHAR(128) NULL,
  address VARCHAR(255) NOT NULL,
  longitude DOUBLE NOT NULL,
  latitude DOUBLE NOT NULL,
  avg_price BIGINT UNSIGNED NULL,
  sold INT UNSIGNED NOT NULL DEFAULT 0,
  comments INT UNSIGNED NOT NULL DEFAULT 0,
  score INT UNSIGNED NOT NULL DEFAULT 0,
  open_hours VARCHAR(32) NULL,
  status VARCHAR(16) NOT NULL,
  aggregate_version BIGINT UNSIGNED NOT NULL,
  occurred_at DATETIME(6) NOT NULL,
  projected_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (shop_id),
  KEY idx_shop_discovery_boundary (status,city_code,category_id,type_id,shop_id),
  KEY idx_shop_discovery_district (city_code,district_code,status,shop_id),
  CONSTRAINT chk_shop_discovery_category CHECK (category_id IN (1,2)),
  CONSTRAINT chk_shop_discovery_score CHECK (score BETWEEN 0 AND 50),
  CONSTRAINT chk_shop_discovery_status CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE product_discovery_projection (
  product_id BIGINT UNSIGNED NOT NULL,
  shop_id BIGINT UNSIGNED NOT NULL,
  title VARCHAR(120) NULL,
  sub_title VARCHAR(255) NULL,
  product_type VARCHAR(16) NOT NULL,
  price_amount BIGINT UNSIGNED NULL,
  market_amount BIGINT UNSIGNED NULL,
  total_use_count INT UNSIGNED NULL,
  sold_count INT UNSIGNED NOT NULL DEFAULT 0,
  available_stock INT UNSIGNED NOT NULL DEFAULT 0,
  review_status VARCHAR(16) NOT NULL,
  sale_status VARCHAR(16) NULL,
  sale_begin_time DATETIME NULL,
  sale_end_time DATETIME NULL,
  aggregate_version BIGINT UNSIGNED NOT NULL,
  occurred_at DATETIME(6) NOT NULL,
  projected_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (product_id),
  KEY idx_product_discovery_shop_sale
    (shop_id,review_status,sale_status,available_stock,sale_begin_time,sale_end_time,product_id),
  KEY idx_product_discovery_shop_sold (shop_id,sold_count,price_amount,product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE discovery_projection_checkpoint (
  projection_name VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_service VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  last_event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  last_occurred_at DATETIME(6) NULL,
  last_aggregate_version BIGINT UNSIGNED NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (projection_name,source_service)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
