const path = require('path');

module.exports = ({ config }) => {
  return {
    ...config,
    android: {
      ...config.android,
      googleServicesFile: process.env.GOOGLE_SERVICES_JSON ?? config.android?.googleServicesFile,
    },
    plugins: [
      ...(config.plugins || []),
      'expo-secure-store',
      './plugins/withNotificationListener',
      './plugins/withLinkHandler',
    ],
  };
};
