package io.github.xiaowuiot.env.platform.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 异步攒批写入：关闭时把剩下的写完，关闭后不再接收；重新打开后照常写。
 */
class AsyncBatchWriterTest {

    @Test
    void closedWriterDropsAndReopenedWriterWritesAgain() {
        List<String> written = new CopyOnWriteArrayList<>();
        AsyncBatchWriter<String> writer = new AsyncBatchWriter<>("test", 100, 10, Duration.ofMillis(20),
                written::addAll);
        assertThat(writer.offer("a")).isTrue();
        writer.close();
        assertThat(written).containsExactly("a");
        assertThat(writer.isOpen()).isFalse();

        // 关闭后不接收
        assertThat(writer.offer("b")).isFalse();
        assertThat(writer.dropped()).isEqualTo(1);

        // 重新打开：新的写入线程照常写；重复打开不起第二个线程
        writer.reopen();
        writer.reopen();
        assertThat(writer.isOpen()).isTrue();
        assertThat(writer.offer("c")).isTrue();
        assertThat(writer.offer("d")).isTrue();
        await().atMost(Duration.ofSeconds(5)).until(() -> written.size() == 3);
        assertThat(written).containsExactly("a", "c", "d");
        assertThat(writer.written()).isEqualTo(3);

        writer.close();
        assertThat(writer.offer("e")).isFalse();
    }
}
