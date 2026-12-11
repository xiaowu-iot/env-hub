package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.model.CallPurpose;
import io.github.xiaowuiot.env.ai.model.ChatRequest;
import io.github.xiaowuiot.env.ai.model.ChatResponse;
import io.github.xiaowuiot.env.ai.model.ModelGateway;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Locale;
import java.util.Optional;

/**
 * 用模型把规则结论讲成人话。模型没开、没配、调用失败时返回 empty，调用方照样用规则文案，功能不受影响。
 * <p>
 * 只把规则算出来的结论发给模型（再过一遍 {@link Redactor} 打码），要求它只讲这些事实，不自己推断新的原因。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class ModelNarrator implements AiNarrator {

    private static final String SYSTEM = """
            你是污染源自动监测数据传输（HJ 212）的运维工程师。下面是平台用规则和协议库得出的结论（JSON）。
            请把它讲给现场运维人员听：先一句话说结论，再说依据，最后说下一步怎么做。
            只讲 JSON 里有的事实，不要编造新的原因、数值或设备信息；不要输出 JSON，不要用表格，控制在 300 字以内。""";

    private final ModelGateway gateway;
    private final JsonMapper json;

    public ModelNarrator(ModelGateway gateway, JsonMapper json) {
        this.gateway = gateway;
        this.json = json;
    }

    @Override
    public Optional<String> narrate(String task, Object facts, Locale locale) {
        if (!gateway.available()) {
            return Optional.empty();
        }
        try {
            JsonNode tree = Redactor.tree(json.valueToTree(facts));
            String user = "任务：" + task + "\n结论：" + json.writeValueAsString(tree);
            ChatResponse resp = gateway.call(ChatRequest.simple(purpose(task), SYSTEM, user, false), null);
            String text = resp.text();
            return text == null || text.isBlank() ? Optional.empty() : Optional.of(text.strip());
        } catch (RuntimeException e) {
            // 讲解只是锦上添花，失败不影响结论
            log.debug("讲解失败（{}）：{}", task, e.toString());
            return Optional.empty();
        }
    }

    private static CallPurpose purpose(String task) {
        return switch (task) {
            case EXPLAIN_FRAME -> CallPurpose.EXPLAIN;
            case DIAGNOSE -> CallPurpose.DIAGNOSE;
            case ANOMALY -> CallPurpose.ANOMALY;
            case PATROL -> CallPurpose.PATROL;
            default -> CallPurpose.AGENT;
        };
    }
}
