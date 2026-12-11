package io.github.xiaowuiot.env.access.codec;

import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * 协议库交上来的报文 → 总线事件（详细设计 2.1）。应答（9013 / 9014）由协议库按 Flag 的应答位回，这里只发事件，
 * 返回的 future 立即完成。
 * <ul>
 *   <li>2011 → DATA_RTD；2051 / 2061 / 2031 → DATA_STAT（平台提取回来的标 fetched，按命令跟踪归上的带命令 ID）</li>
 *   <li>2013、2021、2041、2052、2062、2081、2111 和其他 2xxx → DATA_OTHER</li>
 *   <li>3015、3019、3020 → SITE_INFO；1014 → KEY_EVENT（REQUESTED）</li>
 * </ul>
 */
public final class UplinkPublisher implements Hj212Server.Listener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Set<String> SITE_INFO = Set.of(Hj212Commands.OVER_LIMIT_SAMPLE, Hj212Commands.GET_SN,
            Hj212Commands.GET_INFO);

    private final EventBus bus;
    private final DeviceStore registry;
    private final ProtocolZone zone;
    private final Clock clock;
    private final Counter upMessages;
    private volatile BiConsumer<Session, Hj212Packet> keyRequestHandler = (s, p) -> {
    };

    public UplinkPublisher(EventBus bus, DeviceStore registry, ProtocolZone zone, Clock clock, MeterRegistry meters) {
        this.bus = bus;
        this.registry = registry;
        this.zone = zone;
        this.clock = clock;
        this.upMessages = meters == null ? null
                : Counter.builder("eh.access.messages").tag("direction", "up").register(meters);
    }

    /** 统计数据回包归哪条命令，命令网关接上；没接时都归不上（平台按补采任务认领）。 */
    private volatile Function<Hj212Packet, Long> commandOwner = p -> null;

    public void commandOwner(Function<Hj212Packet, Long> owner) {
        this.commandOwner = owner;
    }

    /** 现场机请求换钥（1014）时调用，带上请求来自的会话（连接），自动换钥在这里接上。 */
    public void onKeyRequest(BiConsumer<Session, Hj212Packet> handler) {
        this.keyRequestHandler = handler;
    }

    @Override
    public CompletionStage<Void> onPacket(Session session, Hj212Packet p) {
        if (upMessages != null) {
            upMessages.increment();
        }
        Instant now = clock.instant();
        String version = Versions.name(p.version());
        registry.detected(p.getMn(), version);
        DeviceRef device = registry.resolve(p.getMn());
        HubEvent event = toEvent(device, version, p, now);
        if (event != null) {
            bus.publish(event);
        }
        if (Hj212Commands.SECRET_KEY.equals(p.getCn())) {
            keyRequestHandler.accept(session, p);
        }
        return CompletableFuture.completedFuture(null);
    }

    HubEvent toEvent(DeviceRef device, String version, Hj212Packet p, Instant now) {
        String cn = p.getCn();
        Instant dataTime = dataTime(p.getParam("DataTime"), now);
        return switch (cn) {
            case Hj212Commands.REALTIME -> new HubEvent.RtdReported(device, version, dataTime, p.isRefill(),
                    p.getFactors(), now);
            case Hj212Commands.MINUTE -> stat(device, version, p, HubEvent.Period.MINUTE, dataTime, now);
            case Hj212Commands.HOUR -> stat(device, version, p, HubEvent.Period.HOUR, dataTime, now);
            case Hj212Commands.DAY -> stat(device, version, p, HubEvent.Period.DAY, dataTime, now);
            case Hj212Commands.SECRET_KEY -> new HubEvent.KeyEvent(device, HubEvent.KeyAction.REQUESTED,
                    p.getParam("SKCreateTime"), null, now);
            default -> {
                if (Hj212Commands.GET_INFO.equals(cn)) {
                    yield new HubEvent.SiteInfoReported(device, version, cn, dataTime, infoByPolId(p), now);
                }
                if (SITE_INFO.contains(cn)) {
                    yield new HubEvent.SiteInfoReported(device, version, cn, dataTime, p.getFactors(), now);
                }
                if (cn.length() == 4 && cn.charAt(0) == '2') {
                    yield new HubEvent.OtherDataReported(device, version, cn, dataTime, p.isRefill(),
                            withParams(p), now);
                }
                yield null;
            }
        };
    }

    /**
     * 3020 现场机信息按「监测因子（PolId）→ InfoId → 值」组织：同一包里 PolId 后面的 i 编码都属于这个因子，
     * 没有 PolId 的（数采仪、辅助设备的信息）放在空编码下。
     */
    static Map<String, Map<String, String>> infoByPolId(Hj212Packet p) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        String pol = "";
        for (Hj212Packet.Item it : p.getItems()) {
            if (it.code() == null) {
                if ("PolId".equals(it.field())) {
                    pol = it.value() == null ? "" : it.value();
                }
                continue;
            }
            if ("Info".equals(it.field())) {
                out.computeIfAbsent(pol, k -> new LinkedHashMap<>()).put(it.code(), it.value());
            }
        }
        return out;
    }

    /**
     * 其他数据：因子照常，报文里不属于因子的参数（如 2081 的 RestartTime）放在空编码下；DataTime 已经单独给出，不重复放。
     */
    static Map<String, Map<String, String>> withParams(Hj212Packet p) {
        Map<String, String> params = new LinkedHashMap<>(p.getParams());
        params.remove("DataTime");
        if (params.isEmpty()) {
            return p.getFactors();
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        out.put("", params);
        out.putAll(p.getFactors());
        return out;
    }

    private HubEvent stat(DeviceRef device, String version, Hj212Packet p, HubEvent.Period period,
                          Instant dataTime, Instant now) {
        Long commandId = owner(p);
        return new HubEvent.StatReported(device, version, p.getCn(), period, dataTime, p.isRefill(),
                p.isRequested() || commandId != null, commandId, p.getFactors(), now);
    }

    private Long owner(Hj212Packet p) {
        try {
            return commandOwner.apply(p);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** DataTime 按协议时区（北京时间）解析，没有或格式不对时用收到的时间。 */
    private Instant dataTime(String s, Instant fallback) {
        if (s == null || s.length() < 14) {
            return fallback;
        }
        try {
            return LocalDateTime.parse(s.substring(0, 14), TIME).atZone(zone.zone()).toInstant();
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }
}
