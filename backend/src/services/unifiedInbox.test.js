import { describe, expect, it, vi } from 'vitest';

// Mock the accountAccess module
vi.mock('./accountAccess.js', () => ({
  getUserAccessibleAccountIds: vi.fn(async (userId, isAdmin) => {
    if (isAdmin) {
      return ['included', 'excluded', 'legacy', 'admin-only'];
    }
    return ['included', 'legacy'];
  }),
}));

import { resolveAccountScope } from './unifiedInbox.js';

describe('resolveAccountScope', () => {
  it('excludes opted-out accounts from unified scope and includes legacy rows for regular user', async () => {
    const result = await resolveAccountScope('user1');
    expect(result).toEqual({
      accountIds: ['included', 'legacy'],
      resolvedAccountId: null,
    });
  });

  it('includes all accounts for admin user', async () => {
    const result = await resolveAccountScope('admin1', null, true);
    expect(result).toEqual({
      accountIds: ['included', 'excluded', 'legacy', 'admin-only'],
      resolvedAccountId: null,
    });
  });

  it('keeps an account available when it is explicitly selected by a user with access', async () => {
    const result = await resolveAccountScope('user1', 'included');
    expect(result).toEqual({
      accountIds: ['included'],
      resolvedAccountId: 'included',
    });
  });

  it('falls back to unified scope for an account the user does not have access to', async () => {
    const result = await resolveAccountScope('user1', 'admin-only');
    expect(result).toEqual({
      accountIds: ['included', 'legacy'],
      resolvedAccountId: null,
    });
  });

  it('admin can access any account explicitly', async () => {
    const result = await resolveAccountScope('admin1', 'admin-only', true);
    expect(result).toEqual({
      accountIds: ['admin-only'],
      resolvedAccountId: 'admin-only',
    });
  });
});