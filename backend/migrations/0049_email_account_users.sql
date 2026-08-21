-- Add email_account_users table for shared email account access
-- This enables many-to-many relationship between users and email accounts

CREATE TABLE IF NOT EXISTS email_account_users (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  email_account_id UUID NOT NULL REFERENCES email_accounts(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at TIMESTAMPTZ DEFAULT NOW(),
  UNIQUE (email_account_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_email_account_users_user_id ON email_account_users(user_id);
CREATE INDEX IF NOT EXISTS idx_email_account_users_account_id ON email_account_users(email_account_id);

-- Migration: For existing accounts, grant access to their current owner
-- This preserves backward compatibility - existing accounts remain accessible to their owners
INSERT INTO email_account_users (email_account_id, user_id, created_at)
SELECT id, user_id, created_at
FROM email_accounts
ON CONFLICT (email_account_id, user_id) DO NOTHING;

-- Also grant admin users access to all accounts (for admin panel functionality)
-- We'll handle this in the authorization logic instead of pre-populating