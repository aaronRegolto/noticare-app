import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Notifications from 'expo-notifications';
import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { AppState } from 'react-native';

import { logError } from '@/src/services/logger';

const unreadNotificationKey = 'noticare.community-notification-unread.v1';

type CommunityNotificationIndicatorContextValue = {
  hasUnreadCommunityNotification: boolean;
  markCommunityNotificationsRead: () => Promise<void>;
  setCommunityScreenFocused: (focused: boolean) => void;
};

const CommunityNotificationIndicatorContext = createContext<CommunityNotificationIndicatorContextValue | undefined>(
  undefined,
);

function isCommunityNotification(notification: Notifications.Notification) {
  return notification.request.content.data?.screen === 'community';
}

export function CommunityNotificationIndicatorProvider({ children }: { children: React.ReactNode }) {
  const [hasUnreadCommunityNotification, setHasUnreadCommunityNotification] = useState(false);
  const communityScreenFocused = useRef(false);

  const markCommunityNotificationUnread = useCallback(async () => {
    if (communityScreenFocused.current) return;
    setHasUnreadCommunityNotification(true);
    await AsyncStorage.setItem(unreadNotificationKey, 'true');
  }, []);

  const markCommunityNotificationsRead = useCallback(async () => {
    setHasUnreadCommunityNotification(false);
    await AsyncStorage.setItem(unreadNotificationKey, 'false');
    const presented = await Notifications.getPresentedNotificationsAsync();
    await Promise.all(
      presented
        .filter(isCommunityNotification)
        .map((notification) => Notifications.dismissNotificationAsync(notification.request.identifier)),
    );
  }, []);

  const setCommunityScreenFocused = useCallback((focused: boolean) => {
    communityScreenFocused.current = focused;
  }, []);

  const refreshPresentedNotifications = useCallback(async () => {
    if (communityScreenFocused.current) return;
    const presented = await Notifications.getPresentedNotificationsAsync();
    if (communityScreenFocused.current || !presented.some(isCommunityNotification)) return;
    await markCommunityNotificationUnread();
  }, [markCommunityNotificationUnread]);

  useEffect(() => {
    let active = true;
    void AsyncStorage.getItem(unreadNotificationKey)
      .then((saved) => {
        if (active && !communityScreenFocused.current && saved === 'true') setHasUnreadCommunityNotification(true);
        return refreshPresentedNotifications();
      })
      .catch((error) => logError('community-notification-indicator-load-failed', error));

    const receivedSubscription = Notifications.addNotificationReceivedListener((notification) => {
      if (isCommunityNotification(notification)) {
        void markCommunityNotificationUnread().catch((error) =>
          logError('community-notification-indicator-save-failed', error),
        );
      }
    });
    const appStateSubscription = AppState.addEventListener('change', (state) => {
      if (state === 'active') {
        void refreshPresentedNotifications().catch((error) =>
          logError('community-notification-indicator-refresh-failed', error),
        );
      }
    });

    return () => {
      active = false;
      receivedSubscription.remove();
      appStateSubscription.remove();
    };
  }, [markCommunityNotificationUnread, refreshPresentedNotifications]);

  const value = useMemo(
    () => ({
      hasUnreadCommunityNotification,
      markCommunityNotificationsRead,
      setCommunityScreenFocused,
    }),
    [hasUnreadCommunityNotification, markCommunityNotificationsRead, setCommunityScreenFocused],
  );

  return (
    <CommunityNotificationIndicatorContext.Provider value={value}>
      {children}
    </CommunityNotificationIndicatorContext.Provider>
  );
}

export function useCommunityNotificationIndicator() {
  const context = useContext(CommunityNotificationIndicatorContext);
  if (!context) throw new Error('useCommunityNotificationIndicator must be used within its provider');
  return context;
}
