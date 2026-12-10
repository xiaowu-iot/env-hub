package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * 协议库按 MN 取密钥和加密登记：密钥从 {@link KeyVault} 取（新的在前），加密要求按数采仪档案。
 * 没登记的数采仪按 OPTIONAL（只有明文 CRC 对不上、或者像密文时才试解密）。
 */
@Slf4j
public final class VaultKeyLookup implements Hj212Codecs.KeyLookup {

    private final KeyVault vault;
    private final DeviceRegistry registry;

    public VaultKeyLookup(KeyVault vault, DeviceRegistry registry) {
        this.vault = vault;
        this.registry = registry;
    }

    @Override
    public List<byte[]> keys(String mn) {
        return vault.keys(mn);
    }

    @Override
    public Mode mode(String mn) {
        EncryptMode m = registry.encryptMode(mn);
        return switch (m) {
            case NONE -> Mode.NONE;
            case REQUIRED -> Mode.REQUIRED;
            case OPTIONAL -> Mode.OPTIONAL;
        };
    }

    @Override
    public void onDecrypted(String mn, int keyIndex) {
        if (keyIndex > 0) {
            log.info("数采仪 {} 还在用上一把密钥", mn);
        }
    }
}
