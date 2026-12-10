package io.github.xiaowuiot.env.access.state;

import io.github.xiaowuiot.env.access.crypto.KeyExpiryReminder;
import io.github.xiaowuiot.env.access.raw.RawCaptureWriter;

/**
 * 接入层只在有数据库时才跑的后台活：设备状态、抓包、密钥到期提醒。没有数据库时三个都是 null。
 * 关闭时按依赖倒序停掉。
 */
public final class AccessBackground implements AutoCloseable {

    private final DeviceStateTracker states;
    private final RawCaptureWriter captures;
    private final KeyExpiryReminder reminder;

    public AccessBackground(DeviceStateTracker states, RawCaptureWriter captures, KeyExpiryReminder reminder) {
        this.states = states;
        this.captures = captures;
        this.reminder = reminder;
    }

    public static AccessBackground none() {
        return new AccessBackground(null, null, null);
    }

    public DeviceStateTracker states() {
        return states;
    }

    public RawCaptureWriter captures() {
        return captures;
    }

    public KeyExpiryReminder reminder() {
        return reminder;
    }

    @Override
    public void close() {
        if (reminder != null) {
            reminder.close();
        }
        if (captures != null) {
            captures.close();
        }
        if (states != null) {
            states.close();
        }
    }
}
