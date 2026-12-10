package io.github.xiaowuiot.env.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalFileStoreTest {

    @TempDir
    Path dir;

    @Test
    void putOpenDelete() throws Exception {
        FileStore store = new LocalFileStore(dir, ZoneId.of("Asia/Shanghai"));
        String key = store.put("media", "a.JPG", "hello".getBytes(StandardCharsets.UTF_8));

        assertThat(key).matches("media/\\d{8}/[0-9a-f-]{36}\\.jpg");
        try (var in = store.open(key).orElseThrow()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
        }
        assertThat(store.size(key)).contains(5L);
        assertThat(store.delete(key)).isTrue();
        assertThat(store.open(key)).isEmpty();
    }

    @Test
    void rejectsPathTraversalAndBadCategory() throws Exception {
        FileStore store = new LocalFileStore(dir, ZoneId.of("UTC"));
        assertThatThrownBy(() -> store.open("../etc/passwd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.open("media/20260101/..%2F..")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.put("../x", "a.txt", new byte[1])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void dropsSuspiciousExtensions() throws Exception {
        FileStore store = new LocalFileStore(dir, ZoneId.of("UTC"));
        assertThat(store.put("export", "report.tar.gz/../../x", new byte[1])).doesNotContain("..");
        assertThat(store.put("export", "noext", new byte[1])).doesNotContain(".");
    }
}
