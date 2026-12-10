package io.github.xiaowuiot.env.core.device;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 数采仪通信密钥（HJ 212—2025 SM4）的保管：只以密文保存，取用时才解开；不打日志、不出现在接口返回里。
 * <p>
 * 每台数采仪有当前密钥和上一把密钥（换钥过渡期，用来解晚到的数据）。
 */
public interface KeyVault {

    /** 可用的密钥，新的在前；没有登记返回空列表。 */
    List<byte[]> keys(String mn);

    /** 登记或替换当前密钥（初始密钥或管理员重置），不保留上一把。 */
    void put(String mn, String key, String skCreateTime);

    /** 换钥成功：新密钥成为当前密钥，原来的当前密钥变成上一把，过渡期后失效。 */
    void rotate(String mn, String newKey, String skCreateTime);

    void remove(String mn);

    /** 当前密钥的可公开信息：指纹（SHA-256 前 8 位）、创建时间、到期时间。 */
    Optional<KeyInfo> info(String mn);

    /**
     * @param fingerprint  SHA-256(密钥) 的前 8 位十六进制（大写），如 {@code 8E9916C5}；不含密钥原文字符
     * @param skCreateTime 报文里的 SKCreateTime 原样
     */
    record KeyInfo(String fingerprint, String skCreateTime, Instant createdAt, Instant expiresAt) {
    }
}
