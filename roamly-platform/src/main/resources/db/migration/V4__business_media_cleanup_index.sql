-- Support bounded global cleanup without changing business ownership or lifecycle rules.
CREATE INDEX idx_business_media_status_expiry
  ON business_media_asset(status, expires_at, id);
