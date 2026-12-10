package io.github.xiaowuiot.env.core.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MasterKeyCipherTest {

    @TempDir
    Path dir;

    @Test
    void generatesMasterKeyAndRoundTrips() throws Exception {
        Path file = dir.resolve("keys/master.key");
        MasterKeyCipher cipher = new MasterKeyCipher(file);
        assertThat(file).exists();

        String sealed = cipher.encrypt("1234567890abcdef");
        assertThat(sealed).startsWith("enc:v1:").doesNotContain("1234567890abcdef");
        // 每次加密 IV 不同，密文不同
        assertThat(cipher.encrypt("1234567890abcdef")).isNotEqualTo(sealed);
        assertThat(cipher.decrypt(sealed)).isEqualTo("1234567890abcdef");
        assertThat(cipher.encrypt(null)).isNull();

        // 同一个主密钥文件，新实例照样能解
        assertThat(new MasterKeyCipher(file).decrypt(sealed)).isEqualTo("1234567890abcdef");
        assertThat(Files.readString(file)).doesNotContain("1234567890abcdef");
    }

    @Test
    void otherMasterKeyCannotDecryptAndErrorHasNoPlaintext() {
        String sealed = new MasterKeyCipher(dir.resolve("a.key")).encrypt("1234567890abcdef");
        MasterKeyCipher other = new MasterKeyCipher(dir.resolve("b.key"));
        assertThatThrownBy(() -> other.decrypt(sealed)).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("1234567890abcdef");
        assertThatThrownBy(() -> other.decrypt("plain")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fingerprintIsSha256Prefix() {
        // SHA-256 前 8 位十六进制，不露密钥字符
        assertThat(MasterKeyCipher.fingerprint("1234567890abcdef")).isEqualTo("8E9916C5");
    }
}
