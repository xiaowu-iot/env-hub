package io.github.xiaowuiot.env.platform.setting;

import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.Getter;
import lombok.experimental.Accessors;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 页面上可以改的系统设置。新增设置项在这里加一个枚举值即可，接口和缓存自动支持。
 * <p>
 * {@code publicRead} 为 true 的项任何登录用户都能读（前端初始化地图要用），其余要 {@code setting:manage}。
 * {@code listed} 为 false 的项有自己的设置页，不在通用的系统设置列表里出现，读写仍走同一套接口；
 * 别的模块通过 {@link io.github.xiaowuiot.env.core.config.RuntimeSettings} 按键读取。
 */
@Getter
@Accessors(fluent = true)
public enum SettingKey {

    PLATFORM_NAME("platform.name", "platform.setting.platform.name", "env-hub", true, v -> v.length() <= 64),
    MAP_TILE_PROVIDER("map.tile-provider", "platform.setting.map.tile-provider", "amap", true,
            v -> v.matches("amap|tianditu|osm|custom")),
    MAP_TILE_URL("map.tile-url", "platform.setting.map.tile-url", "", true, v -> v.length() <= 512),
    MAP_TILE_KEY("map.tile-key", "platform.setting.map.tile-key", "", true, v -> v.length() <= 128),
    MAP_COORDINATE("map.coordinate", "platform.setting.map.coordinate", "GCJ02", true,
            v -> v.matches("WGS84|GCJ02|BD09")),
    MAP_CENTER("map.center", "platform.setting.map.center", "116.397,39.909", true,
            v -> v.matches("-?\\d{1,3}(\\.\\d+)?,-?\\d{1,2}(\\.\\d+)?")),
    MAP_ZOOM("map.zoom", "platform.setting.map.zoom", "11", true, v -> v.matches("\\d{1,2}")),
    /** 未登记数采仪的处理策略，空表示用接入配置 eh.hj212.unknown-device（接入模块读取） */
    UNKNOWN_DEVICE_POLICY("hj212.unknown-device", "platform.setting.hj212.unknown-device", null, false,
            v -> v.matches("AUTO_CREATE|PENDING|REJECT")),
    /**
     * 联网激活（待激活列表、赋码、忽略）只由不受限的用户处理。待激活设备还没有组织，受限用户能看到全平台的硬件信息、
     * 能把别的组织的设备忽略掉或抢先赋码，默认开启
     */
    ACTIVATION_UNRESTRICTED_ONLY("activation.unrestricted-only", "platform.setting.activation.unrestricted-only",
            "true", false, v -> v.matches("true|false"));

    private final String code;
    private final String label;
    /** 默认值；为空表示取配置文件里的值 */
    private final String defaultValue;
    private final boolean publicRead;
    private final boolean listed;
    private final Predicate<String> validator;

    SettingKey(String code, String label, String defaultValue, boolean publicRead, Predicate<String> validator) {
        this(code, label, defaultValue, publicRead, true, validator);
    }

    SettingKey(String code, String label, String defaultValue, boolean publicRead, boolean listed,
               Predicate<String> validator) {
        this.code = code;
        this.label = label;
        this.defaultValue = defaultValue;
        this.publicRead = publicRead;
        this.listed = listed;
        this.validator = validator;
    }

    /** 设置项说明，按当前语言。 */
    public String label() {
        return Messages.get(label);
    }

    public static Optional<SettingKey> ofCode(String code) {
        String c = code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(k -> k.code.equals(c)).findFirst();
    }
}
