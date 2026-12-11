package io.github.xiaowuiot.env.core.device;

import java.time.Instant;
import java.util.List;

/**
 * 报文监视（SPI，由接入模块实现）：每台数采仪在内存里保留最近若干帧收发的原始报文（{@code eh.hj212.recent-frames}）。
 * 2025 加密的报文给解密后的明文并标注；新密钥 NewSK 打码。
 */
public interface FrameMonitor {

    /**
     * 最近的报文，新的在前。
     *
     * @param limit 最多几条
     */
    List<Frame> recent(String mn, int limit);

    /**
     * 一帧报文。
     *
     * @param direction UP 数采仪 → 平台 / DOWN 平台 → 数采仪
     * @param frame     完整一帧（含包头包尾）；加密报文是解密后的明文
     * @param crcOk     CRC 是否正确（CRC 错被丢弃的帧也记）
     * @param decrypted     原帧是 SM4 密文、这里是解密后的明文
     * @param decryptFailed 这一帧是密文、用登记的密钥都解不开（密钥不同步）：frame 里的密文段用十六进制表示
     * @param cn            命令编码，解析不出来为空
     * @param authenticated 来自已通过密码校验、MN 一致的连接（平台下发的也算）。false 的是别的连接冒这个 MN 发来的
     *                      （密码错误、还没通过校验），只单独留少量供排查，页面上灰显
     */
    record Frame(Instant time, String direction, String frame, boolean crcOk, boolean decrypted, boolean decryptFailed,
                 String cn, boolean authenticated) {
    }
}
