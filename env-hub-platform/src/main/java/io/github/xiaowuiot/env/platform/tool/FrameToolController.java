package io.github.xiaowuiot.env.platform.tool;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 报文工具：解析、组包、CRC、SM4。只做计算，不连设备、不写库。
 * <p>
 * 请求里的密钥、密码只在这次计算里用，不打日志；审计只记做了哪种操作，不记报文和密钥。
 */
@Tag(name = "报文工具")
@RestController
@RequestMapping("/api/v1/tools")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('tool:use')")
@RequiredArgsConstructor
public class FrameToolController {

    /** 输入上限：长度字段最多 9999 字节，十六进制写法翻倍，再留些余量 */
    private static final int MAX_INPUT = 40_000;

    private final FrameTools tools;

    public record ParseForm(@NotNull @Size(max = MAX_INPUT) String frame, @Size(max = 64) String key) {
    }

    public record BuildForm(@NotNull @Size(max = 8) String version, @Size(max = 8) String st,
                            @Size(max = 8) String cn, @Size(max = 64) String mn, @Size(max = 64) String pw,
                            Integer flag, @Size(max = 32) String qn, @Size(max = 500) Map<String, String> cp,
                            @Size(max = 10_000) String cpText, @Size(max = 64) String key) {
    }

    public record CrcForm(@NotNull @Size(max = MAX_INPUT) String text) {
    }

    /** hex=true 时 plaintext 按十六进制理解（比如核对 SM4 标准里的测试向量） */
    public record EncryptForm(@NotNull @Size(max = 64) String key, @NotNull @Size(max = MAX_INPUT) String plaintext,
                              Boolean hex) {
    }

    public record DecryptForm(@NotNull @Size(max = 64) String key, @NotNull @Size(max = MAX_INPUT) String ciphertext) {
    }

    @Operation(summary = "解析报文", description = "整帧或只有数据段都行，容忍前后空白、缺包尾；"
            + "CP 是密文（十六进制或附录 A.2 的 {0x..} 写法）时给 key 解密。逐段给出原文、解释和校验结论")
    @Audited(module = "tool", action = "解析报文")
    @PostMapping("/parse")
    public ApiResponse<FrameInspector.Result> parse(@Valid @RequestBody ParseForm form) {
        return ApiResponse.ok(tools.parse(form.frame(), form.key()));
    }

    @Operation(summary = "组包", description = "按版本组一条报文：qn 不填取当前时间，flag 不填按版本要求应答（2017 为 5、2025 为 9）；"
            + "cp（字段 → 值）和 cpText（CP 里的原文）二选一；给 key 时按 2025 版加密 CP")
    @Audited(module = "tool", action = "组包")
    @PostMapping("/frame")
    public ApiResponse<FrameTools.BuildResult> frame(@Valid @RequestBody BuildForm form) {
        return ApiResponse.ok(tools.build(new FrameTools.BuildForm(form.version(), form.st(), form.cn(), form.mn(),
                form.pw(), form.flag(), form.qn(), form.cp(), form.cpText(), form.key())));
    }

    @Operation(summary = "计算 CRC 和长度", description = "text 是数据段（QN 到 CP 结束）；长度按 UTF-8 字节")
    @Audited(module = "tool", action = "计算 CRC")
    @PostMapping("/crc")
    public ApiResponse<FrameTools.CrcResult> crc(@Valid @RequestBody CrcForm form) {
        return ApiResponse.ok(tools.crc(form.text()));
    }

    @Operation(summary = "SM4 加密", description = "ECB、不填充；key 为 16 个字符或 32 位十六进制。"
            + "输入带 CP=&& 时按 HJ 212 只加密 CP 里的内容；长度不是 16 的整数倍时给出提示")
    @Audited(module = "tool", action = "SM4 加密")
    @PostMapping("/sm4/encrypt")
    public ApiResponse<FrameTools.Sm4Result> encrypt(@Valid @RequestBody EncryptForm form) {
        return ApiResponse.ok(tools.encrypt(form.key(), form.plaintext(), Boolean.TRUE.equals(form.hex())));
    }

    @Operation(summary = "SM4 解密", description = "ciphertext 为十六进制（可带空格、逗号、0x、花括号），"
            + "或 CP 里是十六进制密文的整条报文")
    @Audited(module = "tool", action = "SM4 解密")
    @PostMapping("/sm4/decrypt")
    public ApiResponse<FrameTools.Sm4Result> decrypt(@Valid @RequestBody DecryptForm form) {
        return ApiResponse.ok(tools.decrypt(form.key(), form.ciphertext()));
    }
}
