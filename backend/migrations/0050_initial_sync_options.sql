-- Add initial_sync_mode column to email_accounts for configurable initial synchronization
-- Options: 'now' (default), '7days', '30days', 'all'

ALTER TABLE email_accounts
ADD COLUMN IF NOT EXISTS initial_sync_mode VARCHAR(20) NOT NULL DEFAULT 'now';

-- Add a column to track whether initial sync has been completed
ALTER TABLE email_accounts
ADD COLUMN IF NOT EXISTS initial_sync_completed BOOLEAN NOT NULL DEFAULT false;

-- Add comment for documentation
COMMENT ON COLUMN email_accounts.initial_sync_mode IS 'Initial sync behavior: now (default), 7days, 30days, all';
COMMENT ON COLUMN email_accounts.initial_sync_completed IS 'Whether the initial synchronization has completed';