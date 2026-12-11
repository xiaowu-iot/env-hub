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
    DAU_KEY("eh_dau_key", "key_enc");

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
