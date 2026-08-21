import { describe, it, expect, vi, beforeEach } from 'vitest';

vi.mock('./db.js', () => ({ query: vi.fn() }));

const { query } = await import('./db.js');

// We need to mock accountAccess in a way that allows per-test control
let getUserAccessibleAccountIdsMock = vi.fn();
vi.mock('./accountAccess.js', () => ({
  getUserAccessibleAccountIds: (...args) => getUserAccessibleAccountIdsMock(...args),
}));

import { listMessages } from './messageService.js';

beforeEach(() => {
  query.mockClear();
  getUserAccessibleAccountIdsMock.mockClear();
});

describe('listMessages — account scope', () => {
  it('returns empty result immediately when user has no enabled accounts', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce([]);

    const result = await listMessages({ userId: 'user-1' });

    expect(result).toEqual({ messages: [], total: 0 });
    // query should NOT be called because we return early
    expect(query).not.toHaveBeenCalled();
  });

  it('falls back to unified inbox when accountId is not owned by the user', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy']);
    query
      .mockResolvedValueOnce({ rows: [{ n: 5 }] })                  // folder count
      .mockResolvedValueOnce({ rows: [{ id: 'msg-1', folder: 'INBOX' }] }); // messages

    const result = await listMessages({ userId: 'user-1', accountId: 'acc-other' });

    // Unified inbox returns the cached total from the folder sum query
    expect(result.total).toBe(5);
    expect(result.resolvedAccountId).toBeNull();

    // The folder count query should have used total_count (not unread_count)
    const countSql = query.mock.calls[0][0];
    expect(countSql).toContain('total_count');
    expect(countSql).not.toContain('unread_count');
  });

  it('uses only opted-in accounts for the unified inbox', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy']);
    query
      .mockResolvedValueOnce({ rows: [{ n: 1 }] })
      .mockResolvedValueOnce({ rows: [] });

    await listMessages({ userId: 'user-1' });

    expect(query.mock.calls[0][1]).toEqual([['included', 'legacy']]);
    expect(query.mock.calls[1][1][0]).toEqual(['included', 'legacy']);
  });

  it('keeps an opted-out account available in its direct account view', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy', 'excluded']);
    query
      .mockResolvedValueOnce({ rows: [{ total_count: 2, unread_count: 1 }] })
      .mockResolvedValueOnce({ rows: [{ id: 'msg-1' }] });

    const result = await listMessages({
      userId: 'user-1',
      accountId: 'excluded',
    });

    expect(result.resolvedAccountId).toBe('excluded');
    expect(query.mock.calls[0][1]).toEqual(['excluded', 'INBOX']);
  });
});

describe('listMessages — total count selection', () => {
  it('sums unread_count across accounts for unified inbox when unreadOnly=true', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy']);
    query
      .mockResolvedValueOnce({ rows: [{ n: 7 }] })                          // folder count
      .mockResolvedValueOnce({ rows: [] });                                  // messages

    const result = await listMessages({ userId: 'user-1', unreadOnly: 'true' });

    expect(result.total).toBe(7);

    const countSql = query.mock.calls[0][0];
    expect(countSql).toContain('unread_count');
    expect(countSql).not.toContain('total_count');
  });

  it('sums total_count across accounts for unified inbox when unreadOnly is not set', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy']);
    query
      .mockResolvedValueOnce({ rows: [{ n: 42 }] })                         // folder count
      .mockResolvedValueOnce({ rows: [] });                                  // messages

    const result = await listMessages({ userId: 'user-1' });

    expect(result.total).toBe(42);

    const countSql = query.mock.calls[0][0];
    expect(countSql).toContain('total_count');
    expect(countSql).not.toContain('unread_count');
  });

  it('reads unread_count from folder row for specific account when unreadOnly=true', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy', 'acc-1']);
    query
      .mockResolvedValueOnce({ rows: [{ unread_count: 3 }] })
      .mockResolvedValueOnce({ rows: [] });

    const result = await listMessages({ userId: 'user-1', accountId: 'acc-1', unreadOnly: 'true' });

    expect(result.total).toBe(3);
    const countSql = query.mock.calls[0][0];
    expect(countSql).toContain('unread_count');
    // The query selects both total_count and unread_count, but we only use unread_count
    expect(query.mock.calls[0][1]).toEqual(['acc-1', 'INBOX']);
  });

  it('reads total_count from folder row for specific account when unreadOnly is not set', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy', 'acc-1']);
    query
      .mockResolvedValueOnce({ rows: [{ total_count: 17 }] })
      .mockResolvedValueOnce({ rows: [] });

    const result = await listMessages({ userId: 'user-1', accountId: 'acc-1' });

    expect(result.total).toBe(17);
    const countSql = query.mock.calls[0][0];
    expect(countSql).toContain('total_count');
    // The query selects both total_count and unread_count, but we only use total_count
    expect(query.mock.calls[0][1]).toEqual(['acc-1', 'INBOX']);
  });
});

describe('listMessages — thread_totals scoping', () => {
  it('scopes thread_totals to INBOX when viewing a specific account INBOX', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy', 'acc-1']);
    query
      .mockResolvedValueOnce({ rows: [{ total_count: 10 }] })
      .mockResolvedValueOnce({ rows: [{ id: 'm1', thread_key: 't1' }] })
      .mockResolvedValueOnce({ rows: [] });

    await listMessages({ userId: 'user-1', accountId: 'acc-1', folder: 'INBOX', threaded: true });

    // The thread_totals CTE should filter to folder = 'INBOX' (uses parameter $2 for specific account)
    const threadTotalsSql = query.mock.calls.find(call => call[0].includes('thread_totals'));
    expect(threadTotalsSql).toBeDefined();
    expect(threadTotalsSql[0]).toContain("AND folder = $2");
  });

  it('counts thread messages across all folders when viewing a non-INBOX folder', async () => {
    getUserAccessibleAccountIdsMock.mockResolvedValueOnce(['included', 'legacy', 'acc-1']);
    query
      .mockResolvedValueOnce({ rows: [{ total_count: 10 }] })
      .mockResolvedValueOnce({ rows: [{ id: 'm1', thread_key: 't1' }] })
      .mockResolvedValueOnce({ rows: [] });

    await listMessages({ userId: 'user-1', accountId: 'acc-1', folder: 'Sent', threaded: true });

    // The thread_totals CTE should NOT filter by folder when folder != 'INBOX'
    const threadTotalsSql = query.mock.calls.find(call => call[0].includes('thread_totals'));
    expect(threadTotalsSql).toBeDefined();
    expect(threadTotalsSql[0]).not.toContain("AND folder = 'INBOX'");
  });
});