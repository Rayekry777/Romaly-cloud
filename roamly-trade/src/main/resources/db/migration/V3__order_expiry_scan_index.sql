-- Bounded 30-second expiry scans must not walk the full order table.
ALTER TABLE voucher_order
  ADD INDEX idx_order_status_payment_expire (status, payment_expire_time, id);
