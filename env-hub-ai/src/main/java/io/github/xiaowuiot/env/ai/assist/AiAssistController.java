package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.ai.assist.anomaly.AnomalyService;
import io.github.xiaowuiot.env.ai.assist.diagnosis.DiagnosisService;
import io.github.xiaowuiot.env.ai.assist.frame.FrameExplainService;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 辅助：报文解读、接入诊断、数据异常研判。结论都由规则算出，配了模型时再附上讲解；
 * 跟随 AI 总开关，关着时回「未启用」。
 */
@Tag(name = "AI 辅助")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AiAssistController {

    private final AssistGate gate;
    private final FrameExplainService frames;
    private final DiagnosisService diagnosis;
    private final AnomalyService anomalies;
    private final DiagnosisStore store;
    private final DataScopes scopes;

    /**
     * 报文和密钥都不加校验注解：校验失败的提示会把原值带进日志。
     *
     * @param frame   一帧报文（文本或整帧十六进制）
     * @param version 已知版本 2005 / 2017 / 2025，可空
     * @param key     2025 版密钥，只用来解密，可空
     */
    public record ExplainForm(String frame, String version, String key) {

        @Override
        public String toString() {
            return "ExplainForm[version=" + version + "]";
        }
    }

    @Operation(summary = "报文解读", description = "协议库逐段拆、逐项检查（版本、长度、CRC、分隔符、DataTime 语义、ST / CN、加密、"
            + "版本差异），配了模型时附讲解。密钥只用于解密，不记录、不发给模型")
    @PreAuthorize("hasAuthority('ai:use')")
    @PostMapping("/explain-frame")
    public ApiResponse<FrameExplainService.Explanation> explain(@RequestBody ExplainForm form) {
        gate.requireEnabled();
        return ApiResponse.ok(frames.explain(form.frame(), form.version(), form.key()));
    }

    @Operation(summary = "接入诊断", description = "为什么不在线 / 解不开密文 / 分包丢了 / 时间偏 / 数据断续 / 标记长期异常："
            + "看设备状态、最近报文、上下线记录、命令记录、密钥、未登记列表，给结论、依据和处理建议；结果存档")
    @PreAuthorize("hasAuthority('ai:use') and hasAuthority('dau:view')")
    @PostMapping("/diagnose/{dauId}")
    public ApiResponse<DiagnosisService.Result> diagnose(@PathVariable long dauId) {
        gate.requireEnabled();
        return ApiResponse.ok(diagnosis.diagnose(dauId));
    }

    @Operation(summary = "数据异常研判", description = "恒值、突变、标记、同站工况参数的相关性、现场机信息（3020）对照，"
            + "给出仪器问题还是真实排放变化的倾向和依据；period 不填按时间跨度自动选；结果存档")
    @PreAuthorize("hasAuthority('ai:use') and hasAuthority('data:view')")
    @PostMapping("/anomaly")
    public ApiResponse<AnomalyService.Result> anomaly(@RequestBody AnomalyService.Request req) {
        gate.requireEnabled();
        return ApiResponse.ok(anomalies.analyze(req));
    }

    /**
     * @param kind ACCESS 接入诊断 / ANOMALY 数据异常研判，空为全部
     */
    @Operation(summary = "诊断、研判记录", description = "按数据范围，新的在前")
    @PreAuthorize("hasAuthority('ai:use')")
    @GetMapping("/diagnoses")
    public ApiResponse<PageResult<DiagnosisStore.Record>> diagnoses(String kind, Long dauId, Long siteId,
                                                                     PageQuery page) {
        gate.requireEnabled();
        return ApiResponse.ok(store.page(scopes.current(), kind, dauId, siteId, page));
    }
}
