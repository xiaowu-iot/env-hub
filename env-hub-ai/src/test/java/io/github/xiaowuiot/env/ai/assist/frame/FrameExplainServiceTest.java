package io.github.xiaowuiot.env.ai.assist.frame;

import io.github.xiaowuiot.env.ai.assist.AiNarrator;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报文解读的讲解：没有模型时用规则文案；有模型时发过去的内容里没有访问密码、密钥；模型出错不影响结果。
 */
class FrameExplainServiceTest {

    static final String DATA = "QN=20260315093000012;ST=32;CN=2011;PW=Zq9x7w;MN=010000A8900016F000169DC0;Flag=9;"
            + "CP=&&DataTime=20260315093000;w01018-Rtd=25.6,w01018-Flag=N;w21003-Rtd=1.32,w21003-Flag=N&&";
    static final String KEY = "K3y0K3y0K3y0K3y0";

    @Test
    void ruleTextWithoutModel() {
        FrameExplainService service = new FrameExplainService((task, facts, locale) -> Optional.empty());
        FrameExplainService.Explanation e = service.explain(Hj212Format.frame(DATA), null, null);
        assertThat(e.narrativeByModel()).isFalse();
        assertThat(e.narrative()).contains("2025").contains("2011");
        assertThat(e.checks()).isNotEmpty();
        assertThat(e.segments()).isNotEmpty();
    }

    @Test
    void modelNeverSeesPasswordOrKey() {
        AtomicReference<Object> seen = new AtomicReference<>();
        AtomicReference<String> task = new AtomicReference<>();
        AiNarrator narrator = (t, facts, locale) -> {
            task.set(t);
            seen.set(facts);
            return Optional.of("讲解");
        };
        FrameExplainService service = new FrameExplainService(narrator);
        byte[] cipher = Hj212Format.frameBytes(DATA, KEY.getBytes(StandardCharsets.US_ASCII));
        FrameExplainService.Explanation e = service.explain(HexFormat.of().formatHex(cipher), "2025", KEY);
        assertThat(e.decrypted()).isTrue();
        assertThat(e.narrative()).isEqualTo("讲解");
        assertThat(e.narrativeByModel()).isTrue();
        assertThat(task.get()).isEqualTo(AiNarrator.EXPLAIN_FRAME);
        String json = JsonMapper.builder().build().writeValueAsString(seen.get());
        assertThat(json).doesNotContain("Zq9x7w").doesNotContain(KEY).contains("w01018");
        // 返回给用户的结果里也没有密钥
        assertThat(JsonMapper.builder().build().writeValueAsString(e)).doesNotContain(KEY);
    }

    @Test
    void modelFailureFallsBackToRules() {
        FrameExplainService service = new FrameExplainService((t, f, l) -> {
            throw new IllegalStateException("模型挂了");
        });
        FrameExplainService.Explanation e = service.explain(Hj212Format.frame(DATA), null, null);
        assertThat(e.narrativeByModel()).isFalse();
        assertThat(e.narrative()).isNotBlank();
    }
}
