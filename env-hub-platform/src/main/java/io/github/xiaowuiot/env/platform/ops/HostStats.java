package io.github.xiaowuiot.env.platform.ops;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;

/**
 * 主机层面的 CPU、内存。HotSpot / OpenJDK 提供 com.sun.management 扩展，其他 JVM 取不到时用 -1 表示。
 *
 * @param processCpu  本进程 CPU 占用 0~1
 * @param systemCpu   整机 CPU 占用 0~1
 * @param loadAverage 最近 1 分钟系统负载（Windows 上没有，为 -1）
 */
record HostStats(int cores, double processCpu, double systemCpu, double loadAverage, long memoryTotal,
                 long memoryFree) {

    static HostStats read() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            return new HostStats(os.getAvailableProcessors(), clamp(sun.getProcessCpuLoad()), clamp(sun.getCpuLoad()),
                    os.getSystemLoadAverage(), sun.getTotalMemorySize(), sun.getFreeMemorySize());
        }
        return new HostStats(os.getAvailableProcessors(), -1, -1, os.getSystemLoadAverage(), -1, -1);
    }

    private static double clamp(double v) {
        return v < 0 || Double.isNaN(v) ? -1 : Math.min(1, v);
    }
}
