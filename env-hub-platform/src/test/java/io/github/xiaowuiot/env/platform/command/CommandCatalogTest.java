package io.github.xiaowuiot.env.platform.command;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 命令目录：按版本开放（详细设计 3.5）、专门流程的命令、参数校验和组包写法。
 */
class CommandCatalogTest {

    private final CommandCenterService service = new CommandCenterService(null, null, null, null, null, null, null,
            new ProtocolZone(ZoneId.of("Asia/Shanghai")),
            Clock.fixed(Instant.parse("2026-12-10T06:30:00Z"), ZoneOffset.UTC));

    private static CommandCatalog.Command cmd(String cn) {
        return CommandCatalog.find(cn).orElseThrow();
    }

    @Test
    void versionRules() {
        for (String cn : List.of("3014", "3015", "3016", "3017")) {
            assertThat(cmd(cn).availableFor("2017")).as(cn).isTrue();
            assertThat(cmd(cn).availableFor("2025")).as(cn).isFalse();
        }
        for (String cn : List.of("1002", "1014", "2013", "2052", "2062", "3022", "3024")) {
            assertThat(cmd(cn).availableFor("2025")).as(cn).isTrue();
            assertThat(cmd(cn).availableFor("2017")).as(cn).isFalse();
        }
        // 现场机发起的不在目录里
        for (String cn : List.of("1001", "1013", "2081", "2111", "9015")) {
            assertThat(CommandCatalog.find(cn)).as(cn).isEmpty();
        }
        assertThat(CommandCatalog.ruleVersion("2005")).isEqualTo("2017");
        assertThat(CommandCatalog.ruleVersion("AUTO")).isNull();
        assertThat(List.of("1002", "1014", "1072")).allSatisfy(cn -> assertThat(cmd(cn).dedicated()).isTrue());
        assertThat(CommandCatalog.COMMANDS.stream().filter(CommandCatalog.Command::dedicated).count()).isEqualTo(3);
    }

    @Test
    void paramsConvertedPerVersion() {
        // 时间：ISO 进，北京时间 yyyyMMddHHmmss 出
        Map<String, String> cp = service.params(cmd("2061"), "2017", Map.of("BeginTime", "2026-12-10T00:00:00Z",
                "EndTime", "2026-12-10T10:00:00+08:00"));
        assertThat(cp).containsExactly(Map.entry("BeginTime", "20261210080000"), Map.entry("EndTime", "20261210100000"));
        // 1012 不填时间取平台当前时间
        assertThat(service.params(cmd("1012"), "2025", Map.of())).containsEntry("SystemTime", "20261210143000");
        // 1062：2017 下限 30，2025 下限 1
        assertThatThrownBy(() -> service.params(cmd("1062"), "2017", Map.of("RtdInterval", 10)))
                .isInstanceOf(BizException.class);
        assertThat(service.params(cmd("1062"), "2025", Map.of("RtdInterval", 10))).containsEntry("RtdInterval", "10");
        // 3011：2025 要 CalibrationType，2017 带了算多余参数
        assertThat(service.params(cmd("3011"), "2025", Map.of("PolId", "w01018", "CalibrationType", "1")))
                .containsExactly(Map.entry("PolId", "w01018"), Map.entry("CalibrationType", "1"));
        assertThatThrownBy(() -> service.params(cmd("3011"), "2025", Map.of("PolId", "w01018")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.params(cmd("3011"), "2017", Map.of("PolId", "w01018",
                "CalibrationType", "1"))).isInstanceOf(BizException.class);
        // 3021：值写成 <InfoId>-Info；只能设参数类（i13）
        assertThat(service.params(cmd("3021"), "2025", Map.of("PolId", "w01018", "InfoId", "i13004",
                "Info", "168.0"))).containsEntry("i13004-Info", "168.0").doesNotContainKey("Info");
        assertThatThrownBy(() -> service.params(cmd("3021"), "2025", Map.of("PolId", "w01018", "InfoId", "i11001",
                "Info", "1"))).isInstanceOf(BizException.class);
        // 3016 起始时间 6 位时分秒
        assertThatThrownBy(() -> service.params(cmd("3016"), "2017", Map.of("PolId", "w01018", "CstartTime", "250000",
                "Ctime", 2))).isInstanceOf(BizException.class);
        // 不认识的参数（比如夹带新密码）拒绝
        assertThatThrownBy(() -> service.params(cmd("1011"), "2017", Map.of("NewPW", "123456")))
                .isInstanceOf(BizException.class);
        // 3020 的时间段要么都填要么都不填
        assertThatThrownBy(() -> service.params(cmd("3020"), "2017", Map.of("PolId", "w01018", "InfoId", "i11001",
                "BeginTime", "2026-12-10T00:00:00Z"))).isInstanceOf(BizException.class);
    }

    @Test
    void auditTextMasksSecrets() {
        var form = new CommandCenterService.SendForm(1L, "1072", Map.of("NewPW", "654321"), null);
        assertThat(form.auditText()).doesNotContain("654321").contains("CN=1072");
    }
}
