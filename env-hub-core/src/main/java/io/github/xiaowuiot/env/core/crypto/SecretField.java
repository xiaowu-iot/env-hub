package io.github.xiaowuiot.env.core.crypto;

/**
 * 库里加密存放的字段。加密时的附加认证数据是「表名|字段|行 ID」，密文只在原来那一行解得开。
 * <p>
 * 用行 ID 而不是 MN、kind：{@code eh_dau_key} 换钥时 CURRENT 变 PREVIOUS 只改 kind、不换行，不用重新加密；
 * 改 MN 也不用重新加密访问密码。
 */
public enum SecretField {

    /** 数采仪访问密码 */
    DAU_PASSWORD("eh_dau", "password_enc"),
    /** 数采仪通信密钥（初始、当前、上一把各一行） */
    DAU_KEY("eh_dau_key", "key_enc"),
    /** HJ 212 转发：上级平台的访问密码 */
    FORWARD_PASSWORD("eh_forward_binding", "upstream_pw_enc"),
    /** HJ 212 转发：上级平台的通信密钥（当前） */
    FORWARD_KEY("eh_forward_binding", "upstream_key_enc"),
    /** HJ 212 转发：上级 1014 换钥后保留的上一把密钥 */
    FORWARD_PREVIOUS_KEY("eh_forward_binding", "upstream_prev_key_enc"),
    /** AI 模型接口的 key */
    AI_MODEL_KEY("eh_ai_model", "api_key_enc"),
    /** 数据推送目标配置里的秘密字段（密码、密钥、Webhook 请求头值和地址里的查询串），整份配置是一列 JSON */
    PUSH_TARGET_SECRET("eh_push_target", "config"),
    /** 通知渠道配置里的秘密字段（机器人 / Webhook 地址、加签密钥、请求头值），整份配置是一列 JSON */
    NOTIFY_CHANNEL_SECRET("eh_notify_channel", "config");

    private final String table;
    private final String column;

    SecretField(String table, String column) {
        this.table = table;
        this.column = column;
    }

    public String table() {
        return table;
    }

    public String column() {
        return column;
    }

    /** 这一行这个字段的附加认证数据。 */
    public String aad(long rowId) {
        return table + "|" + column + "|" + rowId;
    }
}
