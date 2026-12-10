package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;

import java.time.Instant;

/**
 * 接入层用到的数采仪档案。不含密钥（密钥在 {@link io.github.xiaowuiot.env.core.device.KeyVault} 里）。
 *
 * @param dauId           档案 ID
 * @param password        访问密码 PW，空表示不校验
 * @param encrypt         加密要求
 * @param detectedVersion 最近一次识别到的协议版本，没连过为空
 * @param autoCreated     是按「自动建档」策略建的
 */
public record DeviceProfile(long dauId, String mn, String password, EncryptMode encrypt, String siteName, Long orgId,
                            String detectedVersion, boolean autoCreated, Instant createdAt) {

    public DeviceProfile withDetectedVersion(String version) {
        return new DeviceProfile(dauId, mn, password, encrypt, siteName, orgId, version, autoCreated, createdAt);
    }

    public boolean passwordMatches(String pw) {
        return password == null || password.isEmpty() || password.equals(pw);
    }
}
