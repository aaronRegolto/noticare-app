const withNotificationListener = require('../withNotificationListener');

describe('withNotificationListener', () => {
  it('adds metadata to a newly-created listener service', async () => {
    const config = withNotificationListener({
      name: 'Test',
      slug: 'test',
      version: '1.0.0',
      plugins: [],
      android: { package: 'com.example.test' },
    });
    const manifest = {
      manifest: {
        $: { 'xmlns:android': 'http://schemas.android.com/apk/res/android' },
        application: [{ $: { 'android:label': '@string/app_name' } }],
      },
    };

    const result = await config.mods.android.manifest({
      ...config,
      modResults: manifest,
      modRequest: {
        projectRoot: process.cwd(),
        platformProjectRoot: `${process.cwd()}\\android`,
        platform: 'android',
        modName: 'manifest',
        introspect: true,
        ignoreExistingNativeFiles: true,
        nextMod: async (modConfig: unknown) => modConfig,
      },
    });
    const services = result.modResults.manifest.application[0].service;
    const listener = services.find(
      (service: { $?: { 'android:name'?: string } }) =>
        service.$?.['android:name'] === '.bridge.SmsNotificationListener',
    );

    expect(listener).toBeDefined();
    expect(listener['meta-data']).toContainEqual({
      $: {
        'android:name': 'android.service.notification.default_filter_types',
        'android:value': 'conversations|alerting|ongoing|silent',
      },
    });
  });
});
