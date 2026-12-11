package io.github.xiaowuiot.env.core.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

        String aad = SecretField.DAU_KEY.aad(1);
        String sealed = cipher.encrypt("1234567890abcdef", aad);
        assertThat(sealed).startsWith("enc:v2:").doesNotContain("1234567890abcdef");
        // 每次加密 IV 不同，密文不同
        assertThat(cipher.encrypt("1234567890abcdef", aad)).isNotEqualTo(sealed);
        assertThat(cipher.decrypt(sealed, aad)).isEqualTo("1234567890abcdef");
        assertThat(cipher.encrypt(null, aad)).isNull();

        // 同一个主密钥文件，新实例照样能解
        assertThat(new MasterKeyCipher(file).decrypt(sealed, aad)).isEqualTo("1234567890abcdef");
        assertThat(Files.readString(file)).doesNotContain("1234567890abcdef");
    }

    @Test
    void otherMasterKeyCannotDecryptAndErrorHasNoPlaintext() {
        String aad = SecretField.DAU_KEY.aad(1);
        String sealed = new MasterKeyCipher(dir.resolve("a.key")).encrypt("1234567890abcdef", aad);
        MasterKeyCipher other = new MasterKeyCipher(dir.resolve("b.key"));
        assertThatThrownBy(() -> other.decrypt(sealed, aad)).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("1234567890abcdef");
        assertThatThrownBy(() -> other.decrypt("plain", aad)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("deprecation")
    void ciphertextIsBoundToItsRowAndLegacyStillReadable() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("m.key")));
        // A 台（行 1）的密码密文复制到 B 台（行 2）：解不开
        String a = secrets.seal(SecretField.DAU_PASSWORD, 1, "123456");
        assertThat(secrets.open(SecretField.DAU_PASSWORD, 1, a)).isEqualTo("123456");
        assertThatThrownBy(() -> secrets.open(SecretField.DAU_PASSWORD, 2, a))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("123456");
        // 同一行换个字段也不行
        assertThatThrownBy(() -> secrets.open(SecretField.DAU_KEY, 1, a)).isInstanceOf(IllegalStateException.class);
        assertThat(SecretFields.isLegacy(a)).isFalse();

        // 旧格式（没有绑定行）照样能读，标为需要升级
        MasterKeyCipher cipher = new MasterKeyCipher(dir.resolve("m.key"));
        String legacy = cipher.encryptLegacy("654321");
        assertThat(legacy).startsWith("enc:v1:");
        assertThat(SecretFields.isLegacy(legacy)).isTrue();
        assertThat(secrets.open(SecretField.DAU_PASSWORD, 99, legacy)).isEqualTo("654321");
    }

    @Test
    void fingerprintIsSha256Prefix() {
        // SHA-256 前 8 位十六进制，不露密钥字符
        assertThat(MasterKeyCipher.fingerprint("1234567890abcdef")).isEqualTo("8E9916C5");
    }

    @Test
    void concurrentFirstStartsAgreeOnOneMasterKey() throws Exception {
        Path file = dir.resolve("shared/keys/master.key");
        int n = 16;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MasterKeyCipher>> all = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                all.add(pool.submit(() -> {
                    go.await();
                    return new MasterKeyCipher(file);
                }));
            }
            go.countDown();
            Set<String> fingerprints = new HashSet<>();
            String sealed = all.get(0).get(30, TimeUnit.SECONDS).encrypt("1234567890abcdef", "t|c|1");
            for (Future<MasterKeyCipher> f : all) {
                MasterKeyCipher c = f.get(30, TimeUnit.SECONDS);
                fingerprints.add(c.masterFingerprint());
                // 谁写的都能被别人解开：大家用的是同一个主密钥
                assertThat(c.decrypt(sealed, "t|c|1")).isEqualTo("1234567890abcdef");
            }
            assertThat(fingerprints).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        // 临时文件都清掉了
        try (var files = Files.list(file.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly("master.key");
        }
    }

    @Test
    void halfWrittenFileIsRetriedUntilComplete() throws Exception {
        Path file = dir.resolve("slow.key");
        Path source = dir.resolve("source.key");
        MasterKeyCipher original = new MasterKeyCipher(source);
        // 另一个进程刚建好文件、还没写完：先是空的，300 毫秒后内容才完整
        Files.writeString(file, "");
        Thread writer = new Thread(() -> {
            try {
                Thread.sleep(300);
                Files.writeString(file, Files.readString(source));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        writer.start();
        MasterKeyCipher reader = new MasterKeyCipher(file);
        writer.join();
        assertThat(reader.masterFingerprint()).isEqualTo(original.masterFingerprint());
    }

    @Test
    void corruptFileFailsAfterRetries() throws Exception {
        Path file = dir.resolve("bad.key");
        Files.writeString(file, "not-a-key");
        assertThatThrownBy(() -> new MasterKeyCipher(file)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("主密钥文件内容不正确");
    }
}
