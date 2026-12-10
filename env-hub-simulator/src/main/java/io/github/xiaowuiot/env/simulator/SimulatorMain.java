package io.github.xiaowuiot.env.simulator;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 命令行数采仪模拟器：
 * <pre>
 * java -jar env-hub-simulator.jar --port=9212 --count=10 --version=2017
 * java -jar env-hub-simulator.jar --version=2025 --encrypt --key=1234567890abcdef --activate
 * </pre>
 * 只造协议报文和合理数值，不带任何演示数据。参数见 {@link SimulatorOptions#usage()}。
 */
public final class SimulatorMain {

    private SimulatorMain() {
    }

    public static void main(String[] args) throws InterruptedException {
        if (Arrays.asList(args).contains("--help") || Arrays.asList(args).contains("-h")) {
            System.out.println(SimulatorOptions.usage());
            return;
        }
        SimulatorOptions options;
        try {
            options = SimulatorOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(SimulatorOptions.usage());
            System.exit(2);
            return;
        }
        Simulator sim = new Simulator(options);
        System.out.printf("Simulating %d device(s), HJ 212-%d, %s, scenario %s -> %s:%d%n", options.count(),
                options.version(), options.medium(), options.scenario(), options.host(), options.port());
        if (options.activate()) {
            sim.devices().forEach(d -> System.out.println("  waiting for activation, hardware SN " + d.hardwareSn()));
        } else {
            sim.devices().stream().limit(5).forEach(d -> System.out.println("  MN " + d.mn()));
            if (options.count() > 5) {
                System.out.println("  ...");
            }
        }
        if (sim.key() != null) {
            System.out.println("  SM4 key " + sim.key() + " (register it on the platform)");
        }
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            sim.close();
            done.countDown();
        }, "simulator-shutdown"));
        sim.start();
        while (!done.await(30, TimeUnit.SECONDS)) {
            System.out.println(sim.summary());
        }
    }
}
