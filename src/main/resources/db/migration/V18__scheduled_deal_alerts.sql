ALTER TABLE flash_deals ADD COLUMN notified_at timestamptz;
UPDATE flash_deals SET notified_at = created_at WHERE starts_at <= now();
CREATE INDEX idx_flash_deals_unnotified ON flash_deals (starts_at) WHERE notified_at IS NULL;
