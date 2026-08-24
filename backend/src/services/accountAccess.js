import { query, pool } from './db.js';

/**
 * Check if a user has access to a specific email account
 * Admins have access to all accounts, and the account's original owner always
 * retains access (preserved by the migration's pre-population).
 */
export async function userHasAccountAccess(userId, accountId, isAdmin = false) {
  if (isAdmin) return true;

  const result = await query(
    `SELECT 1 FROM email_accounts a
     LEFT JOIN email_account_users eau
       ON eau.email_account_id = a.id AND eau.user_id = $2
     WHERE a.id = $1
       AND (eau.user_id IS NOT NULL OR a.user_id = $2)`,
    [accountId, userId]
  );
  return result.rows.length > 0;
}

/**
 * Resolve an account row after verifying access. Returns the account row, or
 * null when the account is absent or the user has no access — so callers can
 * respond 404 (avoiding leaking that an unauthorized account exists).
 */
export async function getAccessibleAccount(accountId, userId, isAdmin = false) {
  const result = await query(
    `SELECT a.* FROM email_accounts a
     LEFT JOIN email_account_users eau
       ON eau.email_account_id = a.id AND eau.user_id = $2
     WHERE a.id = $1
       AND (eau.user_id IS NOT NULL OR a.user_id = $2 OR $3)`,
    [accountId, userId, isAdmin]
  );
  return result.rows[0] || null;
}

/**
 * Get all account IDs a user has access to
 */
export async function getUserAccessibleAccountIds(userId, isAdmin = false) {
  if (isAdmin) {
    const result = await query('SELECT id FROM email_accounts WHERE enabled = true');
    return result.rows.map(row => row.id);
  }

  const result = await query(
    `SELECT DISTINCT ea.id FROM email_accounts ea
     LEFT JOIN email_account_users eau ON ea.id = eau.email_account_id AND eau.user_id = $1
     WHERE ea.enabled = true
       AND (eau.user_id IS NOT NULL OR ea.user_id = $1)`,
    [userId]
  );
  return result.rows.map(row => row.id);
}

/**
 * Get users who have access to a specific email account (including owner)
 */
export async function getAccountUsers(accountId) {
  const result = await query(
    `SELECT u.id, u.username, u.display_name, u.is_admin, u.created_at,
            eau.created_at as granted_at,
            ea.user_id as owner_id
     FROM email_accounts ea
     LEFT JOIN email_account_users eau ON eau.email_account_id = ea.id
     LEFT JOIN users u ON u.id = eau.user_id OR u.id = ea.user_id
     WHERE ea.id = $1
       AND u.id IS NOT NULL
     ORDER BY u.username`,
    [accountId]
  );

  // Deduplicate by user id (owner might also be in email_account_users)
  const seen = new Set();
  const users = [];
  for (const row of result.rows) {
    if (!seen.has(row.id)) {
      seen.add(row.id);
      users.push({
        ...row,
        name: row.display_name || row.username,
        email: row.username,
        hasAccess: true,
        isOwner: row.id === row.owner_id
      });
    }
  }
  return users;
}

/**
 * Grant a user access to an email account
 */
export async function grantAccountAccess(accountId, userId) {
  const result = await query(
    `INSERT INTO email_account_users (email_account_id, user_id, created_at)
     VALUES ($1, $2, NOW())
     ON CONFLICT (email_account_id, user_id) DO NOTHING
     RETURNING *`,
    [accountId, userId]
  );
  return result.rows[0] || null;
}

/**
 * Revoke a user's access to an email account
 */
export async function revokeAccountAccess(accountId, userId) {
  const result = await query(
    'DELETE FROM email_account_users WHERE email_account_id = $1 AND user_id = $2 RETURNING *',
    [accountId, userId]
  );
  return result.rows[0] || null;
}

/**
 * Set the full list of users who have access to an account (replaces existing)
 * Always ensures the account owner retains access.
 */
export async function setAccountUsers(accountId, userIds) {
  // Get the account owner to ensure they always have access
  const ownerResult = await query('SELECT user_id FROM email_accounts WHERE id = $1', [accountId]);
  const ownerId = ownerResult.rows[0]?.user_id;

  // Add owner to userIds if not already present
  if (ownerId && !userIds.includes(ownerId)) {
    userIds = [...userIds, ownerId];
  }

  // Verify all users exist
  if (userIds.length > 0) {
    const usersResult = await query(
      'SELECT id FROM users WHERE id = ANY($1)',
      [userIds]
    );
    if (usersResult.rows.length !== userIds.length) {
      throw new Error('One or more users not found');
    }
  }

  // Use a transaction to atomically replace
  const client = await pool.connect();
  try {
    await client.query('BEGIN');

    // Remove all existing access
    await client.query(
      'DELETE FROM email_account_users WHERE email_account_id = $1',
      [accountId]
    );

    // Add new access
    if (userIds.length > 0) {
      const values = userIds.map((_, i) => `($1, $${i + 2}, NOW())`).join(', ');
      await client.query(
        `INSERT INTO email_account_users (email_account_id, user_id, created_at) VALUES ${values}`,
        [accountId, ...userIds]
      );
    }

    await client.query('COMMIT');
    return { success: true };
  } catch (err) {
    await client.query('ROLLBACK');
    throw err;
  } finally {
    client.release();
  }
}

/**
 * Get all accounts with their user access counts (for admin listing)
 */
export async function getAccountsWithUserCounts() {
  const result = await query(
    `SELECT ea.*,
            COUNT(eau.user_id) as user_count
     FROM email_accounts ea
     LEFT JOIN email_account_users eau ON ea.id = eau.email_account_id
     GROUP BY ea.id
     ORDER BY ea.sort_order, ea.created_at`
  );
  return result.rows;
}