package io.github.xiaowuiot.env.ai.setting;

import io.github.xiaowuiot.env.ai.model.CallPurpose;
import io.github.xiaowuiot.env.ai.model.ChatRequest;
import io.github.xiaowuiot.env.ai.model.ChatResponse;
import io.github.xiaowuiot.env.ai.model.ModelGateway;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 模型设置：可以配多个，选一个默认。
 * 模型是全平台共用的，改、测试只允许不受数据范围限制的用户（见 {@link ModelProfileService#requireUnrestricted()}）。
 */
@Tag(name = "AI 模型设置")
@RestController
@RequestMapping("/api/v1/ai/models")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('ai:manage')")
@RequiredArgsConstructor
public class ModelProfileController {

    private final ModelProfileService service;
    private final ModelGateway gateway;

    /**
     * @param latencyMs 从发出到收到回答的毫秒数
     * @param model     接口实际返回的模型名
     * @param reply     回答的开头（最多 100 字）
     * @param error     失败原因
     */
    public record TestResult(boolean success, long latencyMs, String model, String reply, String error) {
    }

    @Operation(summary = "模型列表", description = "key 只回指纹 apiKeyFingerprint")
    @GetMapping
    public ApiResponse<List<ModelProfileService.ModelView>> list() {
        return ApiResponse.ok(service.list());
    }

    @Operation(summary = "模型详情")
    @GetMapping("/{id}")
    public ApiResponse<ModelProfileService.ModelView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "新增模型", description = "provider：OPENAI（OpenAI 兼容接口，含 Ollama 等）/ CLAUDE；"
            + "第一个模型自动设为默认；接口地址要过出站检查（默认不许本机、内网，eh.ai.outbound 放行）")
    @Audited(module = "ai", action = "新增模型", target = "#form.name")
    @PostMapping
    public ApiResponse<ModelProfileService.ModelView> create(@Valid @RequestBody ModelProfileService.ModelForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改模型", description = "apiKey 留空表示不改；换了接口地址或类型要重新填 key")
    @Audited(module = "ai", action = "修改模型", target = "#id")
    @PutMapping("/{id}")
    public ApiResponse<ModelProfileService.ModelView> update(@PathVariable long id,
                                                             @Valid @RequestBody ModelProfileService.ModelForm form) {
        return ApiResponse.ok(service.update(id, form));
    }

    @Operation(summary = "删除模型", description = "删的是默认模型时，最早建的另一个启用模型接任默认")
    @Audited(module = "ai", action = "删除模型", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "设为默认")
    @Audited(module = "ai", action = "设置默认模型", target = "#id")
    @PostMapping("/{id}/default")
    public ApiResponse<ModelProfileService.ModelView> makeDefault(@PathVariable long id) {
        return ApiResponse.ok(service.makeDefault(id));
    }

    @Operation(summary = "测试连接", description = "发一句「你好」看能不能回答；失败时 success=false，error 说明原因")
    @PostMapping("/{id}/test")
    public ApiResponse<TestResult> test(@PathVariable long id) {
        service.requireUnrestricted();
        long start = System.nanoTime();
        try {
            ChatResponse resp = gateway.call(service.profile(id), ChatRequest.simple(CallPurpose.TEST,
                    Messages.get("ai.test.system"), Messages.get("ai.test.user"), false), null);
            String reply = resp.text().strip();
            return ApiResponse.ok(new TestResult(true, (System.nanoTime() - start) / 1_000_000, resp.model(),
                    reply.length() > 100 ? reply.substring(0, 100) : reply, null));
        } catch (BizException e) {
            return ApiResponse.ok(new TestResult(false, (System.nanoTime() - start) / 1_000_000, null, null,
                    e.getMessage()));
        }
    }
}
