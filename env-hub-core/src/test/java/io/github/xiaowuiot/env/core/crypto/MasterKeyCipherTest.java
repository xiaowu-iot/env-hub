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
            String sealed = all.get(0).get(30, TimeUnit.SECONDS).encrypt("1234567890abcdef");
            for (Future<MasterKeyCipher> f : all) {
                MasterKeyCipher c = f.get(30, TimeUnit.SECONDS);
                fingerprints.add(c.masterFingerprint());
                // 谁写的都能被别人解开：大家用的是同一个主密钥
                assertThat(c.decrypt(sealed)).isEqualTo("1234567890abcdef");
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
