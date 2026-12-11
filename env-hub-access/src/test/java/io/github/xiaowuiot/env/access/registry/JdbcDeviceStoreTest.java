package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 档案缓存：读库期间台账改了档案（提交后失效），这次读到的旧档案不能留在缓存里
 */
class JdbcDeviceStoreTest {

    static final String MN = "88888880000000000000000001";

    @TempDir
    Path dir;

    @Test
    void profileReadDuringInvalidationIsNotCached() {
        DauStatus[] stored = {DauStatus.ACTIVE};
        Runnable[] duringLoad = {null};
        AtomicInteger loads = new AtomicInteger();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                loads.incrementAndGet();
                DauStatus seen = stored[0];
                Runnable r = duringLoad[0];
                duringLoad[0] = null;
                if (r != null) {
                    // 这次查询读到旧行之后，平台提交了停用并让缓存失效
                    r.run();
                }
                return (List<T>) List.of(new DeviceProfile(1L, MN, null, EncryptMode.NONE, null, null, null, null,
                        false, seen, null, Instant.now()));
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, new SecretFields(new MasterKeyCipher(dir.resolve("master.key"))),
                     Clock.systemUTC(), writer)) {
            duringLoad[0] = () -> {
                stored[0] = DauStatus.DISABLED;
                store.invalidate(MN);
            };
            assertThat(store.find(MN).orElseThrow().disabled()).isFalse();
            assertThat(store.find(MN).orElseThrow().disabled()).isTrue();
            assertThat(store.find(MN).orElseThrow().disabled()).isTrue();
            assertThat(loads).hasValue(2);
        }
    }

    /** 未登记设备：超过列宽的 MN 不记；同一批里一台写库失败不影响其他的 */
    @Test
    void unknownDevicesWrittenOneByOne() {
        String bad = "BAD0000000000000000000001";
        String good = "GOOD000000000000000000001";
        List<String> inserted = new java.util.concurrent.CopyOnWriteArrayList<>();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public <T> List<T> queryForList(String sql, Class<T> elementType) {
                return List.of();
            }

            @Override
            public int update(String sql, Object... args) {
                if (java.util.Arrays.asList(args).contains(bad.substring(0, 24))) {
                    throw new IllegalStateException("写库失败");
                }
                if (sql.startsWith("insert")) {
                    inserted.add((String) args[1]);
                }
                return 0;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, new SecretFields(new MasterKeyCipher(dir.resolve("master.key"))),
                     Clock.systemUTC(), writer)) {
            assertThat(store.seenUnknown("X".repeat(JdbcDeviceStore.MAX_MN_CHARS + 1), "1.2.3.4:5", "PENDING", null))
                    .isFalse();
            store.seenUnknown(bad.substring(0, 24), "1.2.3.4:5", "PENDING", null);
            store.seenUnknown(good.substring(0, 24), "1.2.3.4:6", "PENDING", null);
            store.flushSeen();
            writer.flush();
            assertThat(inserted).containsExactly(good.substring(0, 24));
        }
    }

    /** 待激活：列表有上限（满了新硬件序号不记，已有的照常），同一硬件序号反复发的攒着、每批只写一次 */
    @Test
    void activationsAreCappedAndBatched() {
        List<Object[]> writes = new java.util.concurrent.CopyOnWriteArrayList<>();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public <T> List<T> queryForList(String sql, Class<T> elementType) {
                return List.of();
            }

            @Override
            public int update(String sql, Object... args) {
                if (sql.contains("ACTIVATION")) {
                    writes.add(args);
                }
                return sql.startsWith("update") ? 1 : 0;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, new SecretFields(new MasterKeyCipher(dir.resolve("master.key"))),
                     Clock.systemUTC(), writer)) {
            store.setMaxPendingActivations(2);
            for (int i = 0; i < 100; i++) {
                assertThat(store.activationRequested(candidate("HW1"))).isTrue();
            }
            assertThat(store.activationRequested(candidate("HW2"))).isTrue();
            assertThat(store.activationRequested(candidate("HW3"))).isFalse();
            assertThat(store.activationRequested(candidate("HW1"))).isTrue();
            store.flushSeen();
            writer.flush();
            // 每个硬件序号一条 update，次数累加
            assertThat(writes).hasSize(2);
            assertThat(writes).anySatisfy(a -> {
                assertThat(a[a.length - 1]).isEqualTo("HW1");
                assertThat(a[6]).isEqualTo(101L);
            });
        }
    }

    private static io.github.xiaowuiot.env.core.command.CommandGateway.ActivationCandidate candidate(String sn) {
        return new io.github.xiaowuiot.env.core.command.CommandGateway.ActivationCandidate("c1", sn, null, List.of(),
                "2025", "127.0.0.1:1", Instant.now());
    }
}
