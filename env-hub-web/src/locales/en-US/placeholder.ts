/** Pages not implemented yet: placeholder text. Keys are route names in camelCase */
export default {
  underDevelopment: 'This page is under development',
  plan: {
    alarms:
      'Exceedance, offline, abnormal data flag, constant value, sudden change and expiring key alarms; acknowledge and close.',
    alarmRules: 'Alarm rules: type, scope, parameters and level.',
    frameTools:
      'Frame parsing (field table and checks), framing, length and CRC, SM4 encryption and decryption.',
    forward:
      'Upper HJ 212 platforms, forwarding bindings (upper MN / password / key), forwarding queue and resend.',
    push: 'Push targets (Webhook / MQTT / Kafka), subscriptions, field templates and delivery records.',
    aiAssistant: 'Ask about sites, data and alarms in plain language; commands need confirmation.',
    aiPatrol:
      'Scheduled checks of online rate, key expiry, forwarding links and missing data, with suggested actions.',
    aiModels: 'Model access (OpenAI-compatible API / Claude); keys are stored encrypted.',
    notify: 'DingTalk, WeCom, Feishu, email and Webhook notification channels and policies.',
  },
}
