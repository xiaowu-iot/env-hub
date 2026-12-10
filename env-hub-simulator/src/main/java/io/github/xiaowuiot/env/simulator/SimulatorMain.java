package io.github.xiaowuiot.env.simulator;

/**
 * 命令行数采仪模拟器入口。
 * <p>
 * 计划支持：2005 / 2017 / 2025 三个版本、SM4 加密、联网激活、换钥、分包、补传、故障场景（CRC 错、断线、乱序），
 * 一次模拟多台数采仪。报文编解码用协议库 protocol-hj212，接上后在这里实现。
 */
public final class SimulatorMain {

    private SimulatorMain() {
    }

    public static void main(String[] args) {
        System.out.println("env-hub-simulator 0.1.0-SNAPSHOT");
        System.out.println("HJ 212 data acquisition unit simulator, under development.");
    }
}
