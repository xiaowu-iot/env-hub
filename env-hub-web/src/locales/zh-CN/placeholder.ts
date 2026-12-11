/** 还没实现的页面：占位说明。键是路由名的驼峰形式 */
export default {
  underDevelopment: '这个页面正在开发中',
  plan: {
    alarms: '超标、离线、数据标记异常、恒值、突变、密钥将到期等报警，确认和关闭。',
    alarmRules: '报警规则：类型、范围、参数、级别。',
    frameTools: '报文解析（逐段表格和校验结论）、组包、长度和 CRC 计算、SM4 加解密。',
    forward: '上级 HJ 212 平台、转发绑定（上级 MN / 密码 / 密钥）、转发队列和补发。',
    push: '推送目标（Webhook / MQTT / Kafka）、订阅、字段模板、投递记录。',
    aiAssistant: '自然语言查站点、数据、报警，下发命令时出确认卡片。',
    aiPatrol: '定时巡检在线率、密钥到期、转发链路和缺数，生成处置建议。',
    aiModels: '模型接入（OpenAI 兼容接口 / Claude），key 加密保存。',
    notify: '钉钉、企业微信、飞书、邮件、Webhook 通知渠道和通知策略。',
  },
}
