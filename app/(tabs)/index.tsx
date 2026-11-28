import Ionicons from '@expo/vector-icons/Ionicons';
import { useFocusEffect, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useCallback, useMemo, useRef, useState } from 'react';
import { Alert, AppState, Pressable, ScrollView, StyleSheet, Switch, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import type { CommunityRange } from '@/backend/supabase/types/database.types';
import { BLOCKED_TREND_RANGES, BlockedTrendCard } from '@/src/components/blocked-trend-card';
import { BrandLogo } from '@/src/components/brand-logo';
import { SpotlightTour, type TourStep } from '@/src/components/spotlight-tour';
import { DASHBOARD_TOUR_KEY, useFirstVisitTour } from '@/src/hooks/use-first-visit-tour';
import { messagesTabRef, setActiveTourTab } from '@/src/navigation/tabBarRefs';
import { useSubscription } from '@/src/providers/SubscriptionProvider';
import {
  getCommunityStats,
  normalizedCommunityPercentages,
  summarizeCommunity,
  type CommunityPoint,
} from '@/src/services/community';
import {
  COMMUNITY_REPORT_DAILY_LIMIT,
  flushPendingCommunityNotifications,
  flushNativeCommunityReports,
  flushQueuedPhishingReports,
  getViralPhishingRanking,
  type CommunityDetectedIn,
  type ReportSource,
  type ViralPhishingEntry,
  ViralPhishingRankingUnavailableError,
} from '@/src/services/communityReports';
import { flushNativeTelemetry, flushQueuedThreatEvents } from '@/src/services/eventSync';
import { logError } from '@/src/services/logger';
import {
  getHistory,
  getMonitoringStatus,
  isNativeMonitoringAvailable,
  requestNotificationListenerAccess,
  setScanningEnabled,
  type HistorySummary,
  type MonitoringStatus,
} from '@/src/services/notificationListener';
import { useAppTheme } from '@/src/theme/ThemeProvider';
import type { ThemeColors } from '@/src/theme/palette';

type CommunityState = {
  points: CommunityPoint[];
  source: 'network' | 'cache' | null;
  loading: boolean;
  error: string | null;
};

type ViralState = {
  entries: ViralPhishingEntry[];
  loading: boolean;
  error: string | null;
};

function detectedInLabel(source: CommunityDetectedIn, reportSource: ReportSource) {
  switch (source) {
    case 'manual':
      return 'Manual Scan';
    case 'messages':
      return 'Messages';
    case 'messenger':
      return 'Messenger';
    case 'unknown':
      return reportSource === 'realtime' ? 'Messages or Messenger (app not recorded)' : 'Manual Scan';
  }
}

function statusDetails(status: MonitoringStatus | null, colors: ThemeColors) {
  if (!status)
    return {
      title: 'ANDROID APP REQUIRED',
      description: 'Real-time scanning is not available in this preview. Install the Android app to use it.',
      color: colors.warning,
      active: false,
    };
  switch (status.status) {
    case 'active':
      return {
        title: 'MONITORING ACTIVE',
        description: `Checking ${status.defaultSmsAppName ?? 'your Messages app'} only.`,
        color: colors.accent,
        active: true,
      };
    case 'off':
      return {
        title: 'MONITORING OFF',
        description: 'Real-Time Scanning is currently off.',
        color: colors.headerTextMuted,
        active: false,
      };
    case 'permission_required':
      return {
        title: 'PERMISSION REQUIRED',
        description: 'Allow Android Notification Access to turn on scanning.',
        color: colors.warning,
        active: false,
      };
    case 'service_disconnected':
      return {
        title: 'SERVICE DISCONNECTED',
        description: 'Android has not connected the notification listener yet.',
        color: colors.warning,
        active: false,
      };
    case 'sms_app_unavailable':
      return {
        title: 'MESSAGES APP UNAVAILABLE',
        description: 'Set a default SMS app in Android settings first.',
        color: colors.danger,
        active: false,
      };
  }
}

function Metric({
  icon,
  title,
  value,
  hint,
  green = false,
  colors,
}: {
  icon: keyof typeof Ionicons.glyphMap;
  title: string;
  value: string;
  hint: string;
  green?: boolean;
  colors: ThemeColors;
}) {
  const styles = useThemedStyles(colors);
  return (
    <View style={styles.metricCard}>
      <View style={[styles.metricIcon, green && styles.metricIconGreen]}>
        <Ionicons name={icon} size={24} color="#fff" />
      </View>
      <Text style={styles.metricTitle}>{title}</Text>
      <Text style={[styles.metricValue, green && styles.metricValueGreen]}>{value}</Text>
      <Text style={styles.metricHint}>{hint}</Text>
    </View>
  );
}

export default function DashboardScreen() {
  const router = useRouter();
  const { colors } = useAppTheme();
  const styles = useThemedStyles(colors);
  const { tier: subscriptionTier } = useSubscription();
  const [monitoring, setMonitoring] = useState<MonitoringStatus | null>(null);
  const [savingSwitch, setSavingSwitch] = useState(false);
  const [history, setHistory] = useState<HistorySummary[]>([]);
  const [range, setRange] = useState<CommunityRange>('last_24_hours');
  // The range in a ref too, so refreshing the whole Dashboard doesn't depend on (and re-run for) it.
  const rangeRef = useRef<CommunityRange>('last_24_hours');
  // Each range's latest data, so switching ranges shows it at once instead of a reload.
  const communityCache = useRef(new Map<CommunityRange, Pick<CommunityState, 'points' | 'source'>>());
  const communityRequest = useRef(0);
  const [community, setCommunity] = useState<CommunityState>({ points: [], source: null, loading: true, error: null });
  const [viral, setViral] = useState<ViralState>({ entries: [], loading: true, error: null });
  const [viralSource, setViralSource] = useState<ReportSource>('manual');
  const viralSourceRef = useRef<ReportSource>('manual');
  const viralRequest = useRef(0);
  const tour = useFirstVisitTour(DASHBOARD_TOUR_KEY);

  const scrollRef = useRef<ScrollView>(null);
  const scrollOffsetRef = useRef(0);
  const settingsButtonRef = useRef<View>(null);
  const scanToggleRef = useRef<View>(null);
  const communityCardRef = useRef<View>(null);

  // Scrolls a tour target to the same fixed band below the header on every step, unconditionally.
  // An "only scroll if not already visible" check sounds cheaper, but it means each step's framing
  // depends on wherever the previous step happened to leave the scroll position — which is how a
  // sliver of the prior card ended up lingering right above the highlighted one. Scrolling is
  // instant (not animated) so there is no animation-duration race with the measurement that follows.
  // Uses `measureInWindow` (arch-agnostic) rather than `measureLayout`, whose relative-node
  // argument behaves differently between React Native's old and new architectures.
  const scrollTargetIntoView = useCallback((targetRef: React.RefObject<View | null>) => {
    const node = targetRef.current;
    if (!node) return;
    node.measureInWindow((_x, y) => {
      const targetOffsetFromHeader = 110;
      const delta = y - targetOffsetFromHeader;
      if (Math.abs(delta) < 4) return; // near enough; skip a no-op scroll
      scrollRef.current?.scrollTo({ y: Math.max(0, scrollOffsetRef.current + delta), animated: false });
    });
  }, []);

  const refreshMonitoringAndHistory = useCallback(async () => {
    if (!isNativeMonitoringAvailable()) {
      setMonitoring(null);
      setHistory([]);
      return;
    }
    const [nextStatus, records] = await Promise.all([getMonitoringStatus(), getHistory()]);
    setMonitoring(nextStatus);
    setHistory(records.filter((record) => record.blocked ?? true));
  }, []);

  /**
   * Loads one range's community data. A range already loaded stays on screen while it refreshes,
   * and a slower response for a range the user has since switched away from is ignored. After a
   * successful load, the other ranges load quietly in the background so switching is instant.
   */
  const refreshCommunity = useCallback(async (selectedRange: CommunityRange) => {
    const request = ++communityRequest.current;
    const cached = communityCache.current.get(selectedRange);
    setCommunity(
      cached ? { ...cached, loading: true, error: null } : { points: [], source: null, loading: true, error: null },
    );
    try {
      const result = await getCommunityStats(selectedRange);
      communityCache.current.set(selectedRange, { points: result.points, source: result.source });
      if (request !== communityRequest.current) return;
      setCommunity({ points: result.points, source: result.source, loading: false, error: null });
      if (result.source === 'network') {
        const others = BLOCKED_TREND_RANGES.filter((other) => other !== selectedRange);
        void Promise.allSettled(
          others.map((other) =>
            getCommunityStats(other).then((stats) =>
              communityCache.current.set(other, { points: stats.points, source: stats.source }),
            ),
          ),
        );
      }
    } catch (error) {
      logError('community-stats-load-failed', error);
      if (request !== communityRequest.current) return;
      setCommunity((current) => ({
        ...current,
        loading: false,
        error: current.points.length ? null : 'Community data is unavailable. Check your connection and try again.',
      }));
    }
  }, []);

  const refreshViralRanking = useCallback(async (source: ReportSource) => {
    const request = ++viralRequest.current;
    setViral((current) => ({ ...current, loading: true, error: null }));
    try {
      const entries = await getViralPhishingRanking(source, 10);
      if (request !== viralRequest.current) return;
      setViral({ entries, loading: false, error: null });
    } catch (error) {
      logError('viral-phishing-ranking-load-failed', error);
      if (request !== viralRequest.current) return;
      setViral((current) => ({
        ...current,
        loading: false,
        error:
          error instanceof ViralPhishingRankingUnavailableError
            ? error.message
            : 'Unable to load the most-reported phishing reports.',
      }));
    }
  }, []);

  const refreshDashboard = useCallback(() => {
    void refreshMonitoringAndHistory().catch((error) => logError('dashboard-native-status-failed', error));
    void refreshCommunity(rangeRef.current);
    void flushQueuedThreatEvents();
    void flushNativeTelemetry();
    void Promise.allSettled([
      flushQueuedPhishingReports(),
      flushNativeCommunityReports(),
      flushPendingCommunityNotifications(),
    ]).then(([manualReports, realtimeReports]) => {
      const rateLimited = [manualReports, realtimeReports].reduce(
        (total, result) => total + (result.status === 'fulfilled' ? result.value.rateLimited : 0),
        0,
      );
      if (rateLimited > 0) {
        Alert.alert(
          'Daily community report limit reached',
          `You can report up to ${COMMUNITY_REPORT_DAILY_LIMIT} distinct messages in a rolling 24-hour period. ${rateLimited} queued report${rateLimited === 1 ? ' was' : 's were'} not shared.`,
        );
      }
      if (subscriptionTier === 'pro') void refreshViralRanking(viralSourceRef.current);
    });
  }, [refreshCommunity, refreshMonitoringAndHistory, refreshViralRanking, subscriptionTier]);

  useFocusEffect(
    useCallback(() => {
      refreshDashboard();
      tour.checkNow();
      // Coming back to the app (for example after blocking a message from a real-time warning)
      // doesn't refocus this screen, so refresh on return to the foreground as well.
      const subscription = AppState.addEventListener('change', (state) => {
        if (state === 'active') refreshDashboard();
      });
      return () => subscription.remove();
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [refreshDashboard]),
  );

  const changeScanningConfirmed = useCallback(
    async (enabled: boolean) => {
      setSavingSwitch(true);
      try {
        const next = await setScanningEnabled(enabled);
        setMonitoring(next);
        if (enabled && next.status !== 'active')
          Alert.alert('Scanning could not turn on', statusDetails(next, colors).description);
      } catch (error) {
        logError('scan-switch-failed', error);
        Alert.alert('Unable to change scanning', 'Check Android’s notification settings and try again.');
      } finally {
        setSavingSwitch(false);
      }
    },
    [colors],
  );

  const changeScanning = useCallback(
    async (enabled: boolean) => {
      if (!isNativeMonitoringAvailable()) {
        Alert.alert(
          'Android app required',
          'Real-time scanning is not available in this preview. Install the Android app to turn it on.',
        );
        return;
      }
      if (enabled && !monitoring?.notificationAccessGranted) {
        Alert.alert(
          'Allow Notification Access?',
          'NotiCare needs Android Notification Access to check only the apps you enable in Settings. Other apps are ignored before their notification text is read.',
          [
            { text: 'Not now', style: 'cancel' },
            {
              text: 'Open settings',
              onPress: () => {
                // The user has explicitly switched scanning on. Persist that intent so
                // Android can become Active as soon as access is granted and the app
                // returns, while the listener still sees permission-required until then.
                void setScanningEnabled(true)
                  .then(setMonitoring)
                  .then(() => requestNotificationListenerAccess())
                  .catch(() =>
                    Alert.alert('Settings unavailable', 'Android Notification Access settings could not be opened.'),
                  );
              },
            },
          ],
        );
        return;
      }
      if (!enabled) {
        Alert.alert(
          'Turn off Real-Time Scanning?',
          'With Real-Time Scanning off, NotiCare will no longer check new SMS or Messenger notifications and you may miss phishing, scam, or spam warnings. Existing Messages history stays on this device.',
          [
            { text: 'Keep it on', style: 'cancel' },
            {
              text: 'Turn off',
              style: 'destructive',
              onPress: () => void changeScanningConfirmed(false),
            },
          ],
        );
        return;
      }
      await changeScanningConfirmed(true);
    },
    [monitoring?.notificationAccessGranted, changeScanningConfirmed],
  );

  const summary = useMemo(() => summarizeCommunity(community.points), [community.points]);
  const percentages = normalizedCommunityPercentages([summary.safe, summary.suspicious, summary.dangerous]);
  const now = new Date();
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const monthStart = new Date(now.getFullYear(), now.getMonth(), 1).getTime();
  const blockedToday = history.filter((record) => record.receivedAt >= todayStart).length;
  const blockedThisMonth = history.filter((record) => record.receivedAt >= monthStart).length;
  const monitor = statusDetails(monitoring, colors);

  const tourSteps: TourStep[] = useMemo(
    () => [
      {
        key: 'scan-toggle',
        title: 'Real-Time Scanning',
        description:
          'This switch turns Real-Time Scanning on or off. When it is on, NotiCare checks new SMS notifications from your default Messages app in the background.',
        targetRef: scanToggleRef,
        spotlightOffset: { y: 32 },
      },
      {
        key: 'community',
        title: 'Community Threat Assessment',
        description:
          'These anonymous, aggregated counts show how many messages were rated Dangerous, Suspicious, or Safe — never your own message contents.',
        targetRef: communityCardRef,
        beforeMeasure: () => scrollTargetIntoView(communityCardRef),
        // Align the Android ScrollView measurement with the rendered card.
        spotlightOffset: { y: 48 },
      },
      {
        key: 'messages',
        title: 'Messages',
        description:
          'Blocked notifications are saved in your encrypted, on-device Messages inbox. Open this tab anytime to review what NotiCare caught.',
        targetRef: messagesTabRef,
        // The real tab button renders an elevated outline while this step is active.
        // Avoid a second SVG cut-out: navigator coordinates can drift from its visible button.
        hideCutout: true,
        onEnter: () => setActiveTourTab('messages'),
        onExit: () => setActiveTourTab(null),
      },
      {
        key: 'settings',
        title: 'Settings',
        description:
          'Manage permissions, choose a warning style, switch between light and dark themes, and pick an accent color.',
        targetRef: settingsButtonRef,
        shape: 'circle',
        // Header press targets report above their visible Android position; align to the hamburger.
        spotlightOffset: { y: 48 },
      },
    ],
    [scrollTargetIntoView],
  );

  return (
    // SpotlightTour is a sibling of SafeAreaView, not a child of it: SafeAreaView pads for the
    // top inset, which would shift the overlay's coordinate origin away from the true window
    // origin that `measureInWindow` (used to find each tour target) measures against.
    <>
      <SafeAreaView style={styles.safeArea} edges={['top']}>
        <StatusBar style="light" />
        <View style={styles.appBar}>
          <BrandLogo size={44} />
          <View style={styles.brandCopy}>
            <Text style={styles.brand}>NotiCare</Text>
          </View>
          <Pressable
            ref={settingsButtonRef}
            onPress={() => router.push('/settings')}
            accessibilityRole="button"
            accessibilityLabel="Open settings"
            style={styles.menuButton}
            hitSlop={10}
          >
            <Ionicons name="menu" color="#fff" size={29} />
          </Pressable>
        </View>
        <ScrollView
          ref={scrollRef}
          style={styles.contentArea}
          contentContainerStyle={[styles.content, { paddingBottom: 24 }]}
          showsVerticalScrollIndicator={false}
          onScroll={(event) => {
            scrollOffsetRef.current = event.nativeEvent.contentOffset.y;
          }}
          scrollEventThrottle={16}
        >
          <View style={styles.statusCard}>
            <View style={styles.statusHeading}>
              <View style={styles.statusHeadingCopy}>
                <Text style={styles.statusTitle}>NotiCare</Text>
                <Text style={styles.statusDate}>Your Android SMS protection</Text>
              </View>
            </View>
            <View style={styles.monitorPanel}>
              <View style={styles.monitorTop}>
                <View style={styles.flex}>
                  <Text style={styles.panelLabel}>SYSTEM STATUS</Text>
                  <Text style={[styles.panelStatus, { color: monitor.color }]}>{monitor.title}</Text>
                </View>
                <View style={[styles.liveDot, { backgroundColor: monitor.color }]} />
              </View>
              <Text style={styles.monitorDescription}>{monitor.description}</Text>
              <View style={styles.panelDivider} />
              <View style={styles.scanRow}>
                <View style={styles.scanLabel}>
                  <Ionicons name="power-outline" size={18} color={colors.headerTextMuted} />
                  <Text style={styles.scanText}>Real-Time Scanning</Text>
                </View>
                <View ref={scanToggleRef} style={styles.scanControl} collapsable={false}>
                  <Text style={styles.onText}>{monitoring?.scanningEnabled ? 'ON' : 'OFF'}</Text>
                  <Switch
                    value={Boolean(monitoring?.scanningEnabled)}
                    disabled={savingSwitch}
                    onValueChange={(value) => void changeScanning(value)}
                    trackColor={{ false: '#8391A4', true: colors.accent }}
                    thumbColor="#fff"
                    accessibilityLabel="Turn real-time scanning on or off"
                  />
                </View>
              </View>
            </View>
          </View>

          <View style={styles.matrixCard} ref={communityCardRef} collapsable={false}>
            <View style={styles.matrixHeader}>
              <Ionicons name="warning-outline" size={22} color={colors.warning} />
              <Text style={styles.matrixTitle}>Community Threat Assessment</Text>
              <Pressable
                onPress={() =>
                  Alert.alert(
                    'Threat levels',
                    'Dangerous: strong evidence of phishing. Suspicious: some warning signs, but not enough to confirm a scam. Safe: lower estimated risk — never a guarantee. All counts are anonymous and aggregated.',
                  )
                }
                hitSlop={10}
                accessibilityRole="button"
                accessibilityLabel="Explain community threat levels"
              >
                <Ionicons name="information-circle-outline" size={20} color={colors.textMuted} />
              </Pressable>
            </View>
            <View style={styles.matrixBody}>
              {community.loading && !community.source ? (
                <Text style={styles.muted}>Loading anonymous community data…</Text>
              ) : community.error ? (
                <View>
                  <Text style={styles.errorText}>{community.error}</Text>
                  <Pressable
                    onPress={() => void refreshCommunity(range)}
                    style={styles.retryButton}
                    accessibilityRole="button"
                  >
                    <Text style={styles.retryText}>Retry</Text>
                  </Pressable>
                </View>
              ) : (
                <>
                  <Text style={styles.aggregateNotice}>
                    {community.source === 'cache'
                      ? 'Showing cached anonymous aggregate data (offline).'
                      : 'Anonymous community data.'}
                  </Text>
                  <View style={styles.summaryCards}>
                    <View style={[styles.summaryCard, styles.dangerSummary]}>
                      <Ionicons name="shield-outline" size={18} color={colors.danger} />
                      <Text style={styles.summaryName}>Dangerous</Text>
                      <Text style={[styles.summaryValue, { color: colors.danger }]}>{summary.dangerous}</Text>
                      <Text style={styles.summaryPercent}>{percentages[2]}%</Text>
                    </View>
                    <View style={[styles.summaryCard, styles.warningSummary]}>
                      <Ionicons name="warning-outline" size={18} color={colors.warning} />
                      <Text style={styles.summaryName}>Suspicious</Text>
                      <Text style={[styles.summaryValue, { color: colors.warning }]}>{summary.suspicious}</Text>
                      <Text style={styles.summaryPercent}>{percentages[1]}%</Text>
                    </View>
                    <View style={[styles.summaryCard, styles.safeSummary]}>
                      <Ionicons name="checkmark-circle-outline" size={18} color={colors.success} />
                      <Text style={styles.summaryName}>Safe</Text>
                      <Text style={[styles.summaryValue, { color: colors.success }]}>{summary.safe}</Text>
                      <Text style={styles.summaryPercent}>{percentages[0]}%</Text>
                    </View>
                  </View>
                </>
              )}
            </View>
          </View>

          <BlockedTrendCard
            points={community.points}
            range={range}
            onRangeChange={(next) => {
              if (next === rangeRef.current) return;
              rangeRef.current = next;
              setRange(next);
              void refreshCommunity(next);
            }}
            // Only a range with nothing to show yet gets a spinner; loaded data stays while it refreshes.
            loading={community.loading && !community.source}
            error={community.error}
            fromCache={community.source === 'cache'}
            colors={colors}
          />

          <View style={styles.viralCard}>
            <View style={styles.matrixHeader}>
              <Ionicons name="flame-outline" size={22} color={colors.danger} />
              <Text style={styles.matrixTitle}>Viral Phishing</Text>
            </View>
            <View style={styles.matrixBody}>
              {subscriptionTier !== 'pro' ? (
                <View>
                  <Text style={styles.muted}>
                    Viral phishing rankings are a Pro feature. See reported message previews and which app detected
                    them.
                  </Text>
                  <Pressable
                    onPress={() => router.push('/paywall')}
                    style={styles.retryButton}
                    accessibilityRole="button"
                  >
                    <Text style={styles.retryText}>Upgrade to Pro</Text>
                  </Pressable>
                </View>
              ) : (
                <>
                  <View style={styles.viralTabs} accessibilityRole="tablist">
                    {(
                      [
                        ['manual', 'Manual Scan'],
                        ['realtime', 'Real-time'],
                      ] as const
                    ).map(([source, label]) => {
                      const selected = viralSource === source;
                      return (
                        <Pressable
                          key={source}
                          onPress={() => {
                            if (selected) return;
                            viralSourceRef.current = source;
                            setViralSource(source);
                            void refreshViralRanking(source);
                          }}
                          style={[styles.viralTab, selected && styles.viralTabActive]}
                          accessibilityRole="tab"
                          accessibilityState={{ selected }}
                        >
                          <Text style={[styles.viralTabText, selected && styles.viralTabTextActive]}>{label}</Text>
                        </Pressable>
                      );
                    })}
                  </View>
                  <Text style={styles.aggregateNotice}>
                    Ranked by unique reports. Links and contact details are redacted from message previews.
                  </Text>
                  {viral.loading ? (
                    <Text style={styles.muted}>Loading viral phishing reports…</Text>
                  ) : viral.error ? (
                    <View>
                      <Text style={styles.errorText}>{viral.error}</Text>
                      <Pressable
                        onPress={() => void refreshViralRanking(viralSource)}
                        style={styles.retryButton}
                        accessibilityRole="button"
                      >
                        <Text style={styles.retryText}>Retry</Text>
                      </Pressable>
                    </View>
                  ) : viral.entries.length ? (
                    viral.entries.map((entry, index) => (
                      <View key={entry.reportId} style={[styles.viralRow, index === 0 && styles.viralRowFirst]}>
                        <View style={styles.viralRank}>
                          <Text style={styles.viralRankText}>#{index + 1}</Text>
                        </View>
                        <View style={styles.flex}>
                          <Text numberOfLines={5} style={styles.viralMessage}>
                            {entry.messagePreview}
                          </Text>
                          <Text style={styles.viralRiskScore}>
                            {entry.riskScore == null ? 'Risk score unavailable' : `Risk score ${entry.riskScore}/100`}
                          </Text>
                          <Text style={styles.viralMeta}>
                            Detected in{' '}
                            {entry.detectedIn.map((source) => detectedInLabel(source, viralSource)).join(', ')} ·
                            Reported by {entry.reportCount} {entry.reportCount === 1 ? 'user' : 'users'}
                          </Text>
                        </View>
                      </View>
                    ))
                  ) : (
                    <Text style={styles.muted}>No reported phishing messages in this category yet.</Text>
                  )}
                </>
              )}
            </View>
          </View>

          <Pressable
            style={styles.matrixCard}
            onPress={() => router.push('/community')}
            accessibilityRole="button"
            accessibilityLabel="Open anonymous community alerts"
          >
            <View style={styles.matrixHeader}>
              <Ionicons name="notifications-outline" size={22} color={colors.accent} />
              <Text style={styles.matrixTitle}>Community Alerts</Text>
              <Ionicons name="chevron-forward" size={20} color={colors.textMuted} />
            </View>
            <View style={styles.matrixBody}>
              <Text style={styles.aggregateNotice}>
                Tap to view the anonymous report feed. Links and contact details are redacted; sender names are never
                shown. Enable alerts on that page to receive generic notifications when other users report a message.
              </Text>
            </View>
          </Pressable>

          <View style={styles.localTitleRow}>
            <Text style={styles.localTitle}>On this device</Text>
            <Pressable onPress={() => router.push('/history')} accessibilityRole="button">
              <Text style={styles.historyLink}>View Messages</Text>
            </Pressable>
          </View>
          <View style={styles.metrics}>
            <Metric
              icon="shield-outline"
              title="Blocked today"
              value={String(blockedToday)}
              hint="This device"
              colors={colors}
            />
            <Metric
              icon="trending-down"
              title="Blocked this month"
              value={String(blockedThisMonth)}
              hint="This device"
              green
              colors={colors}
            />
            <Metric
              icon="archive-outline"
              title="Total alerts"
              // The lifetime count, not history.length: only the newest messages are kept as full
              // detail records on-device (see Settings), but this stat keeps counting all-time.
              value={String(monitoring?.lifetimeBlockedCount ?? history.length)}
              hint="All time"
              colors={colors}
            />
          </View>
          <Pressable onPress={() => router.push('/guide')} style={styles.guideCard} accessibilityRole="button">
            <Ionicons name="book-outline" size={22} color={colors.link} />
            <View style={styles.flex}>
              <Text style={styles.guideTitle}>New to NotiCare?</Text>
              <Text style={styles.guideCopy}>Read the User Guide.</Text>
            </View>
            <Ionicons name="chevron-forward" size={20} color={colors.textMuted} />
          </Pressable>
        </ScrollView>
      </SafeAreaView>
      <SpotlightTour steps={tourSteps} visible={tour.visible} onDone={tour.dismiss} colors={colors} />
    </>
  );
}

function useThemedStyles(colors: ThemeColors) {
  return useMemo(() => createStyles(colors), [colors]);
}

function createStyles(colors: ThemeColors) {
  return StyleSheet.create({
    // The safe-area inset is part of the dark app header, not the page surface.
    // This keeps Android's status icons visible over the header on edge-to-edge devices.
    safeArea: { flex: 1, backgroundColor: colors.headerBg },
    contentArea: { flex: 1, backgroundColor: colors.background },
    appBar: {
      height: 66,
      backgroundColor: colors.headerBg,
      paddingHorizontal: 10,
      flexDirection: 'row',
      alignItems: 'center',
      zIndex: 10,
      elevation: 10,
    },
    brandCopy: { marginLeft: 10 },
    brand: { color: '#FFF', fontWeight: '800', fontSize: 16 },
    tagline: { color: colors.headerTextMuted, fontSize: 12, marginTop: 1 },
    menuButton: { marginLeft: 'auto', padding: 4 },
    flex: { flex: 1 },
    content: { padding: 10, gap: 16 },
    statusCard: {
      backgroundColor: colors.headerSurface,
      borderRadius: 14,
      padding: 19,
      shadowColor: '#000',
      shadowOpacity: 0.18,
      shadowRadius: 8,
      elevation: 4,
    },
    statusHeading: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'flex-start' },
    statusHeadingCopy: { flex: 1, paddingRight: 8 },
    statusTitle: { color: '#FFF', fontSize: 22, fontWeight: '800' },
    statusDate: { color: colors.headerTextMuted, marginTop: 5, fontSize: 13 },
    monitorPanel: {
      backgroundColor: colors.scheme === 'dark' ? '#26344A' : '#405168',
      borderColor: colors.scheme === 'dark' ? '#3C4C66' : '#627187',
      borderWidth: 1,
      borderRadius: 10,
      padding: 14,
      marginTop: 17,
    },
    monitorTop: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' },
    panelLabel: { color: colors.headerTextMuted, fontSize: 11 },
    panelStatus: { fontSize: 16, fontWeight: '800', marginTop: 5 },
    liveDot: { width: 11, height: 11, borderRadius: 6 },
    monitorDescription: { color: colors.headerTextMuted, fontSize: 12, marginTop: 8, lineHeight: 17 },
    panelDivider: { backgroundColor: colors.border, height: 1, marginVertical: 13 },
    scanRow: { flexDirection: 'row', alignItems: 'center' },
    scanLabel: { flexDirection: 'row', alignItems: 'center', gap: 9, flex: 1 },
    scanText: { color: '#E0E6EE', fontSize: 13 },
    scanControl: { flexDirection: 'row', alignItems: 'center', height: 24 },
    onText: { color: '#FFF', fontWeight: '700', fontSize: 12, marginRight: 10 },
    matrixCard: {
      backgroundColor: colors.surface,
      borderRadius: 14,
      overflow: 'hidden',
      borderWidth: 1,
      borderColor: colors.border,
      shadowColor: '#000',
      shadowOpacity: 0.07,
      shadowRadius: 8,
      elevation: 2,
    },
    matrixHeader: {
      flexDirection: 'row',
      gap: 9,
      alignItems: 'center',
      backgroundColor: colors.surfaceAlt,
      paddingHorizontal: 18,
      paddingVertical: 18,
    },
    matrixTitle: { fontWeight: '700', fontSize: 17, color: colors.textPrimary, flex: 1 },
    matrixBody: { padding: 16 },
    aggregateNotice: { color: colors.textSecondary, fontSize: 12, lineHeight: 17 },
    viralCard: {
      backgroundColor: colors.surface,
      borderRadius: 14,
      overflow: 'hidden',
      borderWidth: 1,
      borderColor: colors.border,
      shadowColor: '#000',
      shadowOpacity: 0.07,
      shadowRadius: 8,
      elevation: 2,
    },
    viralTabs: {
      flexDirection: 'row',
      padding: 3,
      marginBottom: 12,
      borderRadius: 10,
      backgroundColor: colors.surfaceAlt,
    },
    viralTab: { flex: 1, alignItems: 'center', paddingVertical: 9, borderRadius: 8 },
    viralTabActive: {
      backgroundColor: colors.surface,
      shadowColor: '#000',
      shadowOpacity: 0.08,
      shadowRadius: 4,
      shadowOffset: { width: 0, height: 1 },
      elevation: 1,
    },
    viralTabText: { color: colors.textSecondary, fontSize: 12, fontWeight: '600' },
    viralTabTextActive: { color: colors.textPrimary, fontWeight: '800' },
    viralRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
      paddingVertical: 11,
      borderTopWidth: StyleSheet.hairlineWidth,
      borderColor: colors.border,
    },
    viralRowFirst: { borderTopWidth: 0 },
    viralRank: {
      width: 26,
      height: 26,
      borderRadius: 13,
      backgroundColor: colors.surfaceAlt,
      alignItems: 'center',
      justifyContent: 'center',
    },
    viralRankText: { color: colors.textSecondary, fontWeight: '800', fontSize: 11 },
    viralMessage: { color: colors.textPrimary, fontSize: 13, lineHeight: 18 },
    viralRiskScore: { color: colors.textSecondary, fontSize: 11, fontWeight: '700', marginTop: 5 },
    viralMeta: { color: colors.textMuted, fontSize: 11, marginTop: 4 },
    summaryCards: { flexDirection: 'row', gap: 8, marginTop: 13 },
    summaryCard: { flex: 1, padding: 10, borderRadius: 10, borderWidth: 1, minHeight: 112 },
    dangerSummary: { backgroundColor: colors.dangerSoft, borderColor: colors.danger + '33' },
    warningSummary: { backgroundColor: colors.warningSoft, borderColor: colors.warning + '33' },
    safeSummary: { backgroundColor: colors.successSoft, borderColor: colors.success + '33' },
    summaryName: { color: colors.textSecondary, fontWeight: '700', fontSize: 11, marginTop: 5 },
    summaryValue: { fontWeight: '800', fontSize: 22, marginTop: 6 },
    summaryPercent: { color: colors.textMuted, fontSize: 11, marginTop: 1 },
    muted: { color: colors.textMuted, textAlign: 'center', lineHeight: 19, fontSize: 13 },
    errorText: { color: colors.danger, lineHeight: 19, fontSize: 13 },
    retryButton: {
      alignSelf: 'flex-start',
      backgroundColor: colors.surfaceAlt,
      borderRadius: 8,
      paddingHorizontal: 13,
      paddingVertical: 9,
      marginTop: 10,
    },
    retryText: { color: colors.link, fontWeight: '800', fontSize: 12 },
    localTitleRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginTop: 2 },
    localTitle: { color: colors.textPrimary, fontWeight: '800', fontSize: 16 },
    historyLink: { color: colors.link, fontWeight: '700', fontSize: 12 },
    metrics: { flexDirection: 'row', gap: 8 },
    metricCard: {
      flex: 1,
      backgroundColor: colors.surface,
      minHeight: 142,
      borderRadius: 13,
      alignItems: 'center',
      justifyContent: 'center',
      padding: 8,
      shadowColor: '#000',
      shadowOpacity: 0.09,
      shadowRadius: 7,
      elevation: 2,
    },
    metricIcon: {
      width: 42,
      height: 42,
      borderRadius: 22,
      backgroundColor: colors.headerBg,
      alignItems: 'center',
      justifyContent: 'center',
      marginBottom: 7,
    },
    metricIconGreen: { backgroundColor: colors.accent },
    metricTitle: { color: colors.textSecondary, fontWeight: '700', fontSize: 11, textAlign: 'center' },
    metricValue: { color: colors.textPrimary, fontSize: 23, fontWeight: '800', marginTop: 5 },
    metricValueGreen: { color: colors.success },
    metricHint: { color: colors.textMuted, fontSize: 10, marginTop: 2, textAlign: 'center' },
    guideCard: {
      backgroundColor: colors.accentSoft,
      borderRadius: 13,
      padding: 14,
      flexDirection: 'row',
      gap: 10,
      alignItems: 'center',
    },
    guideTitle: { color: colors.textPrimary, fontWeight: '800' },
    guideCopy: { color: colors.textSecondary, fontSize: 12, marginTop: 2 },
  });
}
