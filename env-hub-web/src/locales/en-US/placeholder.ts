/** Pages not implemented yet: placeholder text. Keys are route names in camelCase */
export default {
  underDevelopment: 'This page is under development',
  plan: {
    dashboard:
      'Online rate, today data arrival rate, exceedance and offline alarms, pending activations, keys about to expire, forwarding link status; site map and recent alarms.',
    siteMap: 'Full-screen map colored by online and alarm status; click a site to see its latest data.',
    realtime:
      'Latest value and data flag of every factor as site cards or a table, exceedances in red; filter by site type and organization.',
    siteDetail:
      'Site, data acquisition unit, version, encryption, online status; real-time data, history charts, data tables, devices and factors, commands, on-site information, frame monitor.',
    history:
      'Query real-time, minute, hourly and daily data across sites and factors; export to Excel / CSV.',
    validity:
      'Site × hour calendar (valid, invalid, missing, stopped), one-click backfill and backfill tasks.',
    alarms:
      'Exceedance, offline, abnormal data flag, constant value, sudden change and expiring key alarms; acknowledge and close.',
    alarmRules: 'Alarm rules: type, scope, parameters and level.',
    sites:
      'Sites (outlets / monitoring points): type, system code, coordinates, organization, factors and limits.',
    daus: 'Data acquisition units: MN, version, encryption, online status, key expiry; pending activation, unregistered devices, keys.',
    instruments: 'Instruments: unique device ID (3019), factor and measuring range.',
    factors: 'Appendix B factor dictionary (water, gas, noise, process, on-site, power) and custom factors.',
    commands:
      'Pick a device, see the commands its version supports, fill in the form and send; a timeline shows 9011 / data / 9012. Command history.',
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
