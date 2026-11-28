export type CommunityAlertRecipient = {
  user_id: string;
  expo_push_token: string;
};

export type CommunityAlertMessage = {
  to: string;
  title: string;
  body: string;
  sound: 'default';
  channelId: 'community-reports';
  data: {
    screen: 'community';
    reportEventId: string;
  };
};

export type CommunityAlertTicket = {
  status?: string;
  details?: { error?: string };
};

export type CommunityAlertFetchResponse = Pick<Response, 'ok' | 'status' | 'json'>;
export type CommunityAlertFetcher = (
  endpoint: string,
  options: { method: 'POST'; headers: Record<string, string>; body: string },
) => Promise<CommunityAlertFetchResponse>;

export const COMMUNITY_ALERT_PUSH_ENDPOINT = 'https://exp.host/--/api/v2/push/send';

export function buildCommunityAlertMessages(
  recipients: readonly CommunityAlertRecipient[],
  reporterId: string,
  eventId: string,
): CommunityAlertMessage[] {
  return recipients
    .filter((recipient) => recipient.user_id !== reporterId)
    .map((recipient) => ({
      to: recipient.expo_push_token,
      title: 'New community report',
      body: 'A suspicious message was reported. Tap to view the redacted community report.',
      sound: 'default',
      channelId: 'community-reports',
      data: { screen: 'community', reportEventId: eventId },
    }));
}

export async function sendCommunityAlertBatch(
  recipients: readonly CommunityAlertRecipient[],
  reporterId: string,
  eventId: string,
  fetcher: CommunityAlertFetcher = fetch,
  accessToken?: string,
): Promise<{ messages: CommunityAlertMessage[]; tickets: CommunityAlertTicket[] }> {
  const messages = buildCommunityAlertMessages(recipients, reporterId, eventId);
  if (!messages.length) return { messages, tickets: [] };

  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
  const response = await fetcher(COMMUNITY_ALERT_PUSH_ENDPOINT, {
    method: 'POST',
    headers,
    body: JSON.stringify(messages),
  });
  if (!response.ok) throw new Error(`Expo Push Service returned ${response.status}.`);

  const result: unknown = await response.json();
  if (!result || typeof result !== 'object' || !('data' in result) || !Array.isArray(result.data)) {
    throw new Error('Expo Push Service returned an invalid ticket response.');
  }
  if (result.data.length !== messages.length || !result.data.every(isCommunityAlertTicket)) {
    throw new Error('Expo Push Service returned an invalid ticket response.');
  }
  return { messages, tickets: result.data };
}

function isCommunityAlertTicket(value: unknown): value is CommunityAlertTicket {
  if (!value || typeof value !== 'object') return false;
  const ticket = value as Record<string, unknown>;
  if (ticket.status !== undefined && typeof ticket.status !== 'string') return false;
  if (ticket.details === undefined) return true;
  if (!ticket.details || typeof ticket.details !== 'object') return false;
  const details = ticket.details as Record<string, unknown>;
  return details.error === undefined || typeof details.error === 'string';
}
