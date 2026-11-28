import {
  COMMUNITY_ALERT_PUSH_ENDPOINT,
  sendCommunityAlertBatch,
  type CommunityAlertFetcher,
} from '../../../backend/supabase/functions/_shared/community-alert';

test('community report alerts are sent to other registered users without message text', async () => {
  const fetcher = jest
    .fn<ReturnType<CommunityAlertFetcher>, Parameters<CommunityAlertFetcher>>()
    .mockResolvedValue(new Response(JSON.stringify({ data: [{ status: 'ok' }, { status: 'ok' }] }), { status: 200 }));
  const { messages } = await sendCommunityAlertBatch(
    [
      { user_id: 'reporter', expo_push_token: 'token-reporter' },
      { user_id: 'recipient-a', expo_push_token: 'token-a' },
      { user_id: 'recipient-b', expo_push_token: 'token-b' },
    ],
    'reporter',
    'event-123',
    fetcher,
  );

  expect(messages.map((message) => message.to)).toEqual(['token-a', 'token-b']);
  expect(messages[0]).toMatchObject({
    title: 'New community report',
    body: 'A suspicious message was reported. Tap to view the redacted community report.',
    channelId: 'community-reports',
    data: { screen: 'community', reportEventId: 'event-123' },
  });
  expect(fetcher).toHaveBeenCalledWith(
    COMMUNITY_ALERT_PUSH_ENDPOINT,
    expect.objectContaining({ method: 'POST', body: JSON.stringify(messages) }),
  );
  expect(JSON.stringify(messages)).not.toContain('private reported text');
  expect(JSON.stringify(messages)).not.toContain('message_text');
});

test('community alerts skip the Expo request when no other users have registered tokens', async () => {
  const fetcher = jest.fn<ReturnType<CommunityAlertFetcher>, Parameters<CommunityAlertFetcher>>();
  const result = await sendCommunityAlertBatch(
    [{ user_id: 'reporter', expo_push_token: 'token-reporter' }],
    'reporter',
    'event-123',
    fetcher,
  );

  expect(result).toEqual({ messages: [], tickets: [] });
  expect(fetcher).not.toHaveBeenCalled();
});
