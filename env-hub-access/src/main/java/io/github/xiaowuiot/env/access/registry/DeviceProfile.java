package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;

import java.time.Instant;

/**
 * 接入层用到的数采仪档案。不含密钥（密钥在 {@link io.github.xiaowuiot.env.core.device.KeyVault} 里）。
 * 访问密码是明文，只在内存里，不打日志（{@link #toString()} 里打码）。
 *
 * @param dauId           档案 ID
 * @param password        访问密码 PW，空表示不校验
 * @param encrypt         加密要求
 * @param siteId          所属站点，没挂站点为空
 * @param detectedVersion 最近一次识别到的协议版本，没连过为空
 * @param autoCreated     是按「自动建档」策略建的
 * @param hardwareSn      2025 联网激活时的硬件序号 i23005，没有为空
 */
public record DeviceProfile(long dauId, String mn, String password, EncryptMode encrypt, Long siteId, String siteName,
                            Long orgId, String detectedVersion, boolean autoCreated, DauStatus status,
                            String hardwareSn, Instant createdAt) {

    public DeviceProfile {
        status = status == null ? DauStatus.ACTIVE : status;
        encrypt = encrypt == null ? EncryptMode.NONE : encrypt;
    }

    public DeviceProfile withDetectedVersion(String version) {
        return new DeviceProfile(dauId, mn, password, encrypt, siteId, siteName, orgId, version, autoCreated, status,
                hardwareSn, createdAt);
    }

    public DeviceProfile withPassword(String newPassword) {
        return new DeviceProfile(dauId, mn, newPassword, encrypt, siteId, siteName, orgId, detectedVersion, autoCreated,
                status, hardwareSn, createdAt);
    }

    public boolean passwordMatches(String pw) {
        return password == null || password.isEmpty() || password.equals(pw);
    }

    public boolean disabled() {
        return status == DauStatus.DISABLED;
    }

    @Override
    public String toString() {
        return "DeviceProfile[dauId=" + dauId + ", mn=" + mn + ", encrypt=" + encrypt + ", siteId=" + siteId
                + ", status=" + status + ", password=" + (password == null || password.isEmpty() ? "" : "***") + "]";
    }
}
