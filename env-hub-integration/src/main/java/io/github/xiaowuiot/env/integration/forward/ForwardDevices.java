package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 转发要用的数采仪档案：MN、版本、系统编码、站点和组织（数据范围），原样透传还要设备自己的访问密码和当前密钥。
 * 直接读台账表（{@code eh_dau}、{@code eh_dau_key}），不依赖平台模块的 Bean：互联角色可以单独部署。
 */
public class ForwardDevices {

    private static final String SELECT = "select d.id, d.mn, d.st, d.protocol_version, d.detected_version, "
            + "d.password_enc, d.encrypt_mode, d.site_id, s.name site_name, s.org_id from eh_dau d "
            + "left join eh_site s on s.id = d.site_id ";

    private final JdbcTemplate jdbc;
    private final SecretFields secrets;

    public ForwardDevices(JdbcTemplate jdbc, SecretFields secrets) {
        this.jdbc = jdbc;
        this.secrets = secrets;
    }

    /**
     * 一台数采仪。
     *
     * @param version     2005 / 2017 / 2025：识别出的优先，其次登记的，都没有按 2017
     * @param encryptMode NONE / OPTIONAL / REQUIRED
     */
    public record Dau(long id, String mn, String st, String version, String passwordEnc, String encryptMode,
                      Long siteId, String siteName, Long orgId) {

        @Override
        public String toString() {
            return "Dau[id=" + id + ", mn=" + mn + ", version=" + version + "]";
        }
    }

    private static final RowMapper<Dau> MAPPER = (rs, i) -> {
        String detected = rs.getString("detected_version");
        String declared = rs.getString("protocol_version");
        String version = detected != null ? detected : declared != null && !"AUTO".equals(declared) ? declared : "2017";
        return new Dau(rs.getLong("id"), rs.getString("mn"), rs.getString("st"), version, rs.getString("password_enc"),
                rs.getString("encrypt_mode"), rs.getObject("site_id", Long.class), rs.getString("site_name"),
                rs.getObject("org_id", Long.class));
    };

    public Optional<Dau> find(long dauId) {
        return jdbc.query(SELECT + "where d.id = ?", MAPPER, dauId).stream().findFirst();
    }

    public Map<Long, Dau> find(Collection<Long> ids) {
        Map<Long, Dau> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        List<Long> list = List.copyOf(ids);
        for (int i = 0; i < list.size(); i += 500) {
            List<Long> chunk = list.subList(i, Math.min(list.size(), i + 500));
            jdbc.query(SELECT + "where d.id in (" + OutboxStore.marks(chunk.size()) + ")", MAPPER, chunk.toArray())
                    .forEach(d -> out.put(d.id(), d));
        }
        return out;
    }

    /** 设备自己的身份（原样透传、按设备身份回上级的请求时用）：解开访问密码和当前密钥。 */
    public FrameComposer.Identity identity(Dau d) {
        String password = d.passwordEnc() == null ? null : secrets.open(SecretField.DAU_PASSWORD, d.id(), d.passwordEnc());
        List<byte[]> keys = jdbc.query("select id, key_enc from eh_dau_key where dau_id = ? and kind = 'CURRENT'",
                (rs, i) -> secrets.open(SecretField.DAU_KEY, rs.getLong("id"), rs.getString("key_enc"))
                        .getBytes(StandardCharsets.US_ASCII), d.id());
        return new FrameComposer.Identity(d.mn(), password, d.st(), VersionBridge.code(d.version()),
                keys.isEmpty() ? null : keys.getFirst());
    }
}
