import { useSyncExternalStore } from 'react';
import {
  clearAuthSession,
  getAuthSession,
  isAdmin,
  isStaff,
  subscribeAuthSession,
  type AuthSession,
} from '@/api/session';

export function useAuth(): {
  session: AuthSession | null;
  isAdmin: boolean;
  isStaff: boolean;
  logout: () => void;
} {
  const session = useSyncExternalStore(subscribeAuthSession, getAuthSession, () => null);
  return {
    session,
    isAdmin: isAdmin(session),
    isStaff: isStaff(session),
    logout: clearAuthSession,
  };
}
