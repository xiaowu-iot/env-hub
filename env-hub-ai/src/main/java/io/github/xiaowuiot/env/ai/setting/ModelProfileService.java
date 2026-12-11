package io.github.xiaowuiot.env.ai.setting;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.model.AnthropicAdapter;
import io.github.xiaowuiot.env.ai.model.ChatProtocol;
import io.github.xiaowuiot.env.ai.model.ModelProfile;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 模型设置：可以配多个，选一个默认。每次调用模型都要取默认模型，所以解密后的结果缓存在内存（不可变快照，整体替换），
 * 改动提交后刷新。
 * <p>
 * key 只写不读：用平台主密钥加密（绑定到这一行），接口只回指纹；修改时 key 留空表示不改。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ModelProfileService {

    /** 缓存多久重新读一次：本节点改动立即刷新，集群里别的节点改的在这个时间内生效 */
    private static final long RELOAD_NANOS = Duration.ofMinutes(1).toNanos();

    private final AiModelRepository repository;
    private final SecretFields secrets;
    private final AiProperties props;
    private final ObjectProvider<DataScopeResolver> scopes;
    private volatile Snapshot active;

    private record Snapshot(ModelProfile profile, long loadedAt) {
    }

    /**
     * @param baseUrl     OpenAI 兼容接口必填（填到 /v1）；Claude 可以留空，用官方地址
     * @param apiKey      新 key；修改时留空表示不改
     * @param temperature 空表示用模型默认值（Claude 不用这个参数）
     * @param isDefault   设为默认模型；第一个模型自动成为默认
     */
    public record ModelForm(@NotBlank @Size(max = 64) String name, @NotNull ChatProtocol provider,
                            @Size(max = 255) String baseUrl, @NotBlank @Size(max = 128) String model,
                            @Size(max = 512) String apiKey,
                            @DecimalMin("0") @DecimalMax("2") Double temperature,
                            @Min(64) @Max(128_000) Integer maxTokens, @Min(5) @Max(600) Integer timeoutSec,
                            Boolean enabled, Boolean isDefault, @Size(max = 255) String remark) {

        @Override
        public String toString() {
            return "ModelForm[" + name + ", " + provider + ", " + baseUrl + ", " + model + ", key="
                    + (apiKey == null || apiKey.isBlank() ? "未改" : Redactor.MASK) + "]";
        }
    }

    /**
     * @param apiKeyFingerprint key 的指纹（SHA-256 前 8 位），没填 key 时为空
     */
    public record ModelView(long id, String name, ChatProtocol provider, String baseUrl, String model,
                            String apiKeyFingerprint, Double temperature, int maxTokens, int timeoutSec,
                            boolean enabled, boolean isDefault, String remark, Instant createdAt, Instant updatedAt) {
    }

    /** 当前生效的模型：启用的默认模型；没有设默认时用最早建的启用模型。都没有时为空。 */
    public Optional<ModelProfile> resolve() {
        Snapshot snapshot = active;
        if (snapshot == null || System.nanoTime() - snapshot.loadedAt() > RELOAD_NANOS) {
            snapshot = reload();
        }
        return Optional.ofNullable(snapshot.profile());
    }

    /** 当前生效模型的设置（状态接口用）。 */
    public Optional<ModelView> current() {
        return resolve().flatMap(p -> repository.findById(p.id())).map(ModelProfileService::view);
    }

    public ModelProfile profile(long id) {
        return toProfile(find(id));
    }

    @Transactional(readOnly = true)
    public List<ModelView> list() {
        return repository.findAllByOrderByIdAsc().stream().map(ModelProfileService::view).toList();
    }

    @Transactional(readOnly = true)
    /**
     * 模型是全平台共用的（所有组织的对话、值守巡检都走默认模型）：增删改、设默认、测试只允许不受数据范围限制的用户，
     * 受组织范围限制的用户（包括拿到「管理员」角色的子组织管理员）只能看。
     */
    public void requireUnrestricted() {
        DataScopeResolver r = scopes.getIfAvailable();
        if (r != null && !r.current().unrestricted()) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("ai.model.globalOnly"));
        }
    }

    public ModelView get(long id) {
        return view(find(id));
    }

    @Transactional
    public ModelView create(ModelForm form) {
        requireUnrestricted();
        if (repository.existsByName(form.name().strip())) {
            throw BizException.i18n(CommonError.CONFLICT, "ai.profile.nameExists", form.name().strip());
        }
        AiModel m = new AiModel();
        // key 加密要绑定行 ID，所以先定 ID
        m.setId(Ids.next());
        apply(m, form);
        boolean first = repository.count() == 0;
        m.setDefaultModel(first || Boolean.TRUE.equals(form.isDefault()));
        repository.save(m);
        if (m.isDefaultModel()) {
            exclusiveDefault(m);
        }
        refreshAfterCommit();
        return view(m);
    }

    @Transactional
    public ModelView update(long id, ModelForm form) {
        requireUnrestricted();
        AiModel m = find(id);
        if (repository.existsByNameAndIdNot(form.name().strip(), id)) {
            throw BizException.i18n(CommonError.CONFLICT, "ai.profile.nameExists", form.name().strip());
        }
        apply(m, form);
        if (Boolean.TRUE.equals(form.isDefault())) {
            m.setDefaultModel(true);
        }
        repository.save(m);
        if (m.isDefaultModel()) {
            exclusiveDefault(m);
        }
        refreshAfterCommit();
        return view(m);
    }

    @Transactional
    public ModelView makeDefault(long id) {
        requireUnrestricted();
        AiModel m = find(id);
        m.setDefaultModel(true);
        repository.save(m);
        exclusiveDefault(m);
        refreshAfterCommit();
        return view(m);
    }

    /** 删的是默认模型时，把最早建的另一个启用模型设为默认。 */
    @Transactional
    public void delete(long id) {
        requireUnrestricted();
        AiModel m = find(id);
        repository.delete(m);
        if (m.isDefaultModel()) {
            repository.findAllByOrderByIdAsc().stream().filter(o -> !o.getId().equals(id)).filter(AiModel::isEnabled)
                    .findFirst().ifPresent(o -> {
                        o.setDefaultModel(true);
                        repository.save(o);
                    });
        }
        refreshAfterCommit();
    }

    /** 默认只能有一个：新设的顶掉旧的。 */
    private void exclusiveDefault(AiModel chosen) {
        for (AiModel other : repository.findAll()) {
            if (!other.getId().equals(chosen.getId()) && other.isDefaultModel()) {
                other.setDefaultModel(false);
                repository.save(other);
            }
        }
    }

    private void apply(AiModel m, ModelForm f) {
        String baseUrl = f.baseUrl() == null ? null : f.baseUrl().strip();
        if (baseUrl != null && !baseUrl.isEmpty()) {
            try {
                URI uri = URI.create(baseUrl);
                if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()) || uri.getHost() == null) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                throw BizException.badRequest(Messages.get("ai.profile.badUrl"));
            }
            new OutboundAddressPolicy(props.getOutbound()).check(baseUrl, CommonError.BAD_REQUEST);
        } else if (f.provider() == ChatProtocol.OPENAI) {
            throw BizException.badRequest(Messages.get("ai.profile.urlRequired"));
        }
        String newBaseUrl = baseUrl == null || baseUrl.isEmpty() ? null : baseUrl;
        boolean keyKept = f.apiKey() == null || f.apiKey().isBlank() || Redactor.MASK.equals(f.apiKey().strip());
        // 换了接口地址还沿用旧 key，等于把看不到的 key 发给新地址：要求重新填写
        boolean targetChanged = m.getCreatedAt() != null
                && (!Objects.equals(m.getBaseUrl(), newBaseUrl) || m.getProvider() != f.provider());
        if (keyKept && targetChanged && m.getApiKeyEnc() != null) {
            throw BizException.badRequest(Messages.get("ai.profile.keyAgain"));
        }
        m.setName(f.name().strip());
        m.setProvider(f.provider());
        m.setBaseUrl(newBaseUrl);
        if (!keyKept) {
            String key = f.apiKey().strip();
            m.setApiKeyEnc(secrets.seal(SecretField.AI_MODEL_KEY, m.getId(), key));
            m.setApiKeyFp(MasterKeyCipher.fingerprint(key));
        }
        m.setModel(f.model().strip());
        m.setTemperature(f.temperature());
        m.setTimeoutSec(f.timeoutSec() == null ? 60 : f.timeoutSec());
        m.setMaxTokens(f.maxTokens() == null ? 4096 : f.maxTokens());
        if (f.enabled() != null) {
            m.setEnabled(f.enabled());
        }
        m.setRemark(f.remark());
    }

    private AiModel find(long id) {
        return repository.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("ai.profile.name")));
    }

    private void refreshAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    active = null;
                }
            });
        } else {
            active = null;
        }
    }

    private Snapshot reload() {
        List<AiModel> all = repository.findAllByOrderByIdAsc().stream().filter(AiModel::isEnabled).toList();
        AiModel chosen = all.stream().filter(AiModel::isDefaultModel).findFirst()
                .orElse(all.isEmpty() ? null : all.getFirst());
        ModelProfile profile = null;
        if (chosen != null) {
            try {
                profile = toProfile(chosen);
            } catch (IllegalStateException e) {
                log.error("模型 {} 的 key 解不开，先不用它：{}", chosen.getName(), e.getMessage());
            }
        }
        Snapshot snapshot = new Snapshot(profile, System.nanoTime());
        active = snapshot;
        return snapshot;
    }

    private ModelProfile toProfile(AiModel m) {
        if (m.getProvider() == null) {
            throw BizException.i18n(AiError.MODEL_NOT_CONFIGURED, "ai.profile.noProvider");
        }
        String baseUrl = m.getBaseUrl() == null && m.getProvider() == ChatProtocol.CLAUDE
                ? AnthropicAdapter.DEFAULT_BASE_URL : m.getBaseUrl();
        return new ModelProfile(m.getId(), m.getName(), m.getProvider(), baseUrl,
                secrets.open(SecretField.AI_MODEL_KEY, m.getId(), m.getApiKeyEnc()), m.getModel(), m.getTemperature(),
                Duration.ofSeconds(m.getTimeoutSec()), m.getMaxTokens());
    }

    static ModelView view(AiModel m) {
        return new ModelView(m.getId(), m.getName(), m.getProvider(), m.getBaseUrl(), m.getModel(), m.getApiKeyFp(),
                m.getTemperature(), m.getMaxTokens(), m.getTimeoutSec(), m.isEnabled(), m.isDefaultModel(),
                m.getRemark(), m.getCreatedAt(), m.getUpdatedAt());
    }
}
