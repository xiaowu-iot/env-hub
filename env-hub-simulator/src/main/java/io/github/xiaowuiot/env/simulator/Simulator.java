package io.github.xiaowuiot.env.simulator;

import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 一组模拟数采仪，共用一个事件循环组。命令行入口和测试都用它：
 * <pre>
 * try (Simulator sim = new Simulator(new SimulatorOptions().port(9212).version(2025).encrypt(true))) {
 *     sim.start();
 *     ...
 * }
 * </pre>
 */
public final class Simulator implements AutoCloseable {

    private final SimulatorOptions options;
    private final EventLoopGroup group;
    private final List<SimulatedDevice> devices = new ArrayList<>();
    private final String key;

    public Simulator(SimulatorOptions options) {
        options.validate();
        this.options = options;
        this.group = new MultiThreadIoEventLoopGroup(Math.min(4, Math.max(1, options.count())), NioIoHandler.newFactory());
        this.key = options.encrypt() ? (options.key() != null ? options.key() : Hj212Crypto.newKey()) : null;
        for (int i = 0; i < options.count(); i++) {
            devices.add(new SimulatedDevice(options, i, group.next(), key));
        }
    }

    public void start() {
        devices.forEach(SimulatedDevice::start);
    }

    public List<SimulatedDevice> devices() {
        return Collections.unmodifiableList(devices);
    }

    public SimulatorOptions options() {
        return options;
    }

    /** 加密时用的密钥（没指定时自动生成的那把），不加密为空。 */
    public String key() {
        return key;
    }

    /** 一行汇总：在线数、发出报文、收到的应答。 */
    public String summary() {
        long online = devices.stream().filter(SimulatedDevice::connected).count();
        long sent = devices.stream().mapToLong(SimulatedDevice::sent).sum();
        long dataAcks = devices.stream().mapToLong(SimulatedDevice::dataAcks).sum();
        long notifyAcks = devices.stream().mapToLong(SimulatedDevice::notifyAcks).sum();
        long requests = devices.stream().mapToLong(SimulatedDevice::commands).sum();
        long refilled = devices.stream().mapToLong(SimulatedDevice::refilled).sum();
        return "online " + online + "/" + devices.size() + ", sent " + sent + ", 9014 " + dataAcks + ", 9013 "
                + notifyAcks + ", requests " + requests + ", refilled " + refilled;
    }

    @Override
    public void close() {
        devices.forEach(SimulatedDevice::stop);
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
    }
}
