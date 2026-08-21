import { getUserAccessibleAccountIds } from './accountAccess.js';

export async function resolveAccountScope(userId, requestedAccountId, isAdmin = false) {
  // Get all account IDs the user has access to
  const accessibleAccountIds = await getUserAccessibleAccountIds(userId, isAdmin);

  const isSpecificAccount = requestedAccountId && accessibleAccountIds.includes(requestedAccountId);

  return {
    accountIds: isSpecificAccount
      ? [requestedAccountId]
      : accessibleAccountIds,
    resolvedAccountId: isSpecificAccount ? requestedAccountId : null,
  };
}
