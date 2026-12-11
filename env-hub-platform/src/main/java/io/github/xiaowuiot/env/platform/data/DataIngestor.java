package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.common.AsyncBatchWriter;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.SiteInfoStore;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 监测数据入库（详细设计 4.4）：订阅总线上的实时、统计、其他数据和现场机信息，按类别放进各自的有界队列，
 * 由写线程攒批写库。总线的消费线程只做入队，不查库；队列满了丢弃并计数（{@code eh.data.dropped}，平台监控里能看到）。
 * <ul>
 *   <li>实时数据 2011 → {@code eh_rtd_yyyyMM}，一条报文一行</li>
 *   <li>分钟 / 小时 / 日 → 按因子一行，重复到达以后到的为准并留痕；补采回包记 source=FETCH 和命令 ID</li>
 *   <li>其他数据 → {@code eh_other_data}；2081 开机时间顺带写设备状态的 boot_at</li>
 *   <li>现场机信息 3020 / 3019 → {@code eh_site_info}，3019 补全监测设备的 sn</li>
 * </ul>
 * 未知因子（字典里没有的编码）按数采仪的 unknown_factor_policy：KEEP 照存，DROP 丢掉。
 */
@Slf4j
public class DataIngestor implements AutoCloseable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final DauCatalog daus;
    private final FactorCatalog factors;
    private final LatestValues latest;
    private final RecordStore records;
    private final StatStore stats;
    private final SiteInfoStore siteInfo;
    private final JdbcTemplate jdbc;
    private final ProtocolZone zone;
    private final JsonMapper json;
    private final Supplier<List<DataHook>> hooks;
    private final AsyncBatchWriter<HubEvent> rtdWriter;
    private final AsyncBatchWriter<HubEvent> statWriter;
    private final AsyncBatchWriter<HubEvent> otherWriter;
    private final AsyncBatchWriter<HubEvent> infoWriter;
    private final EventBus.Subscription subscription;

    public DataIngestor(EventBus bus, DauCatalog daus, FactorCatalog factors, LatestValues latest, RecordStore records,
                        StatStore stats, SiteInfoStore siteInfo, JdbcTemplate jdbc, ProtocolZone zone, JsonMapper json,
                        MeterRegistry meters, int capacity, Supplier<List<DataHook>> hooks) {
        this.daus = daus;
        this.factors = factors;
        this.latest = latest;
        this.records = records;
        this.stats = stats;
        this.siteInfo = siteInfo;
        this.jdbc = jdbc;
        this.zone = zone;
        this.json = json;
        this.hooks = hooks;
        Duration linger = Duration.ofMillis(200);
        this.rtdWriter = new AsyncBatchWriter<>("data-rtd", capacity, 500, linger, this::writeRtd);
        this.statWriter = new AsyncBatchWriter<>("data-stat", capacity, 200, linger, this::writeStat);
        this.otherWriter = new AsyncBatchWriter<>("data-other", Math.max(1000, capacity / 5), 200, linger,
                this::writeOther);
        this.infoWriter = new AsyncBatchWriter<>("data-info", Math.max(1000, capacity / 5), 200, linger,
                this::writeInfo);
        if (meters != null) {
            register(meters, "rtd", rtdWriter);
            register(meters, "stat", statWriter);
            register(meters, "other", otherWriter);
            register(meters, "info", infoWriter);
        }
        this.subscription = bus.subscribe(EventBus.Spec.of("data-store", EventType.DATA_RTD, EventType.DATA_STAT,
                EventType.DATA_OTHER, EventType.SITE_INFO).capacity(65_536), this::onEvent);
    }

    private static void register(MeterRegistry meters, String kind, AsyncBatchWriter<?> w) {
        FunctionCounter.builder("eh.data.written", w, AsyncBatchWriter::written).tag("kind", kind).register(meters);
        FunctionCounter.builder("eh.data.dropped", w, AsyncBatchWriter::dropped).tag("kind", kind).register(meters);
        Gauge.builder("eh.data.queued", w, AsyncBatchWriter::pending).tag("kind", kind).register(meters);
    }

    /** 总线消费线程：只入队。 */
    void onEvent(HubEvent event) {
        if (event.device() == null || event.device().dauId() == null) {
            return;
        }
        switch (event) {
            case HubEvent.RtdReported e -> rtdWriter.offer(e);
            case HubEvent.StatReported e -> statWriter.offer(e);
            case HubEvent.OtherDataReported e -> otherWriter.offer(e);
            case HubEvent.SiteInfoReported e -> infoWriter.offer(e);
            default -> {
            }
        }
    }

    /** 队列里还没写的条数（测试等数据落库用）。 */
    public int pending() {
        return rtdWriter.pending() + statWriter.pending() + otherWriter.pending() + infoWriter.pending();
    }

    public long dropped() {
        return rtdWriter.dropped() + statWriter.dropped() + otherWriter.dropped() + infoWriter.dropped();
    }

    // ---------------- 写线程 ----------------

    private void writeRtd(List<HubEvent> batch) {
        List<RecordStore.Row> rows = new ArrayList<>(batch.size());
        for (HubEvent ev : batch) {
            HubEvent.RtdReported e = (HubEvent.RtdReported) ev;
            DauCatalog.DauInfo dau = daus.cached(e.device().dauId()).orElse(null);
            if (dau == null) {
                continue;
            }
            Map<String, Map<String, String>> values = filter(dau, e.version(), e.values());
            if (values.isEmpty()) {
                continue;
            }
            rows.add(new RecordStore.Row(dau.id(), dau.siteId(), null, e.dataTime(), e.occurredAt(), e.refill(),
                    values));
            latest.putRtd(dau.id(), new LatestValues.Snapshot(e.dataTime(), e.occurredAt(), e.refill(), values));
        }
        if (!rows.isEmpty()) {
            records.writeRtd(rows);
        }
    }

    private void writeStat(List<HubEvent> batch) {
        List<StatRow> rows = new ArrayList<>();
        List<DataHook> hs = hooks.get();
        for (HubEvent ev : batch) {
            HubEvent.StatReported e = (HubEvent.StatReported) ev;
            DauCatalog.DauInfo dau = daus.cached(e.device().dauId()).orElse(null);
            if (dau == null) {
                continue;
            }
            Map<String, Map<String, String>> values = filter(dau, e.version(), e.values());
            if (values.isEmpty()) {
                continue;
            }
            DataTables.Kind kind = DataTables.Kind.valueOf(e.period().name());
            Long commandId = e.commandId();
            if (e.fetched() && commandId == null) {
                for (DataHook h : hs) {
                    commandId = h.attribute(dau.id(), e.period(), e.dataTime());
                    if (commandId != null) {
                        break;
                    }
                }
            }
            String source = e.fetched() || e.commandId() != null ? "FETCH" : "UPLOAD";
            for (Map.Entry<String, Map<String, String>> f : values.entrySet()) {
                StatRow.Parsed p = StatRow.parse(f.getValue());
                rows.add(new StatRow(kind, dau.id(), dau.siteId(), f.getKey(), e.dataTime(), p.values(),
                        p.ext().isEmpty() ? null : json.writeValueAsString(p.ext()), p.flag(), p.eflag(), e.refill(),
                        source, commandId, e.occurredAt()));
            }
            if (kind == DataTables.Kind.MINUTE) {
                latest.putMinute(dau.id(), new LatestValues.Snapshot(e.dataTime(), e.occurredAt(), e.refill(),
                        values));
            }
        }
        if (rows.isEmpty()) {
            return;
        }
        StatStore.Result r = stats.write(rows);
        List<StatRow> changed = new ArrayList<>(r.inserted());
        changed.addAll(r.revised());
        if (!changed.isEmpty()) {
            for (DataHook h : hs) {
                try {
                    h.written(changed);
                } catch (RuntimeException ex) {
                    log.warn("统计数据入库后处理失败：{}", ex.toString());
                }
            }
        }
    }

    private void writeOther(List<HubEvent> batch) {
        List<RecordStore.Row> rows = new ArrayList<>(batch.size());
        List<Object[]> boots = new ArrayList<>();
        for (HubEvent ev : batch) {
            HubEvent.OtherDataReported e = (HubEvent.OtherDataReported) ev;
            DauCatalog.DauInfo dau = daus.cached(e.device().dauId()).orElse(null);
            if (dau == null) {
                continue;
            }
            Map<String, Map<String, String>> values = filter(dau, e.version(), e.values());
            rows.add(new RecordStore.Row(dau.id(), dau.siteId(), e.cn(), e.dataTime(), e.occurredAt(), e.refill(),
                    values));
            if ("2081".equals(e.cn())) {
                Instant boot = protocolTime(e.values().getOrDefault("", Map.of()).get("RestartTime"));
                if (boot != null) {
                    boots.add(new Object[]{DbTimes.toDb(boot), dau.id()});
                }
            }
        }
        if (!rows.isEmpty()) {
            records.writeOther(rows);
        }
        if (!boots.isEmpty()) {
            jdbc.batchUpdate("update eh_device_state set boot_at = ? where dau_id = ?", boots);
        }
    }

    private void writeInfo(List<HubEvent> batch) {
        List<SiteInfoStore.Row> rows = new ArrayList<>();
        for (HubEvent ev : batch) {
            HubEvent.SiteInfoReported e = (HubEvent.SiteInfoReported) ev;
            DauCatalog.DauInfo dau = daus.cached(e.device().dauId()).orElse(null);
            if (dau == null) {
                continue;
            }
            e.values().forEach((pol, items) -> items.forEach((id, value) -> {
                String polId = pol == null || pol.isEmpty() ? null : pol;
                if ("3019".equals(e.cn())) {
                    // 3019：因子 → SN → 设备唯一标识
                    rows.add(new SiteInfoStore.Row(dau.id(), dau.siteId(), e.cn(), "SN", polId, id, value,
                            e.dataTime(), e.occurredAt()));
                } else {
                    rows.add(new SiteInfoStore.Row(dau.id(), dau.siteId(), e.cn(), SiteInfoStore.infoType(id), polId,
                            id, value, e.dataTime(), e.occurredAt()));
                }
            }));
        }
        if (!rows.isEmpty()) {
            siteInfo.write(rows);
        }
    }

    /** 未知因子按数采仪的策略；空编码（报文里不属于因子的参数）不算因子，原样保留。 */
    private Map<String, Map<String, String>> filter(DauCatalog.DauInfo dau, String version,
                                                    Map<String, Map<String, String>> values) {
        if (!"DROP".equals(dau.unknownFactorPolicy())) {
            return values;
        }
        String v = version != null ? version : dau.version();
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        values.forEach((code, fields) -> {
            if (code.isEmpty() || factors.known(code, v)) {
                out.put(code, fields);
            }
        });
        return out;
    }

    private Instant protocolTime(String s) {
        if (s == null || s.length() < 14) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.substring(0, 14), TIME).atZone(zone.zone()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public void close() {
        subscription.close();
        rtdWriter.close();
        statWriter.close();
        otherWriter.close();
        infoWriter.close();
    }
}
