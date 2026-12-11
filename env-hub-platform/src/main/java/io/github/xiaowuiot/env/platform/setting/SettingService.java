package io.github.xiaowuiot.env.platform.setting;

import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.RuntimeSettings;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 系统设置：整表缓存在内存（不可变快照，读无锁），未登记设备策略这种在上行链路上读的设置也不会碰数据库。
 * 本节点修改后立即刷新；集群下其他节点每分钟同步一次。也是 {@link RuntimeSettings} 的实现，给接入等模块按键读取。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SettingService implements RuntimeSettings {

    private final SettingRepository repository;
    private final DataScopeResolver scopes;
    private volatile Map<SettingKey, String> snapshot;

    public String get(SettingKey key) {
        String v = values().get(key);
        if (v != null) {
            return v;
        }
        return key.defaultValue() != null ? key.defaultValue() : configured(key);
    }

    /** {@link RuntimeSettings}：按键取当前值（含默认值），空值和未知的键返回空。 */
    @Override
    public Optional<String> find(String key) {
        return SettingKey.ofCode(key).map(this::get).filter(v -> !v.isBlank());
    }

    /** 全部设置（含默认值），{@code publicOnly} 只返回任何登录用户都能读的项。 */
    public Map<String, String> all(boolean publicOnly) {
        Map<String, String> out = new LinkedHashMap<>();
        Arrays.stream(SettingKey.values())
                .filter(k -> !publicOnly || k.publicRead())
                .forEach(k -> out.put(k.code(), get(k)));
        return out;
    }

    /** 系统设置是全平台共用的（未登记设备策略、联网激活权限等），只有不受限的用户能改。 */
    @Transactional
    public void update(Map<String, String> changes) {
        scopes.requireUnrestricted();
        Map<SettingKey, String> validated = new EnumMap<>(SettingKey.class);
        changes.forEach((code, value) -> {
            SettingKey key = SettingKey.ofCode(code).orElseThrow(() -> BizException.i18n(CommonError.BAD_REQUEST, "platform.setting.unknown", code));
            String v = value == null ? "" : value.trim();
            if (!v.isEmpty() && !key.validator().test(v)) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.setting.invalidValue", key.label());
            }
            validated.put(key, v);
        });
        validated.forEach((key, v) -> {
            Setting s = repository.findBySettingKey(key.code()).orElseGet(() -> {
                Setting n = new Setting();
                n.setSettingKey(key.code());
                return n;
            });
            s.setSettingValue(v.isEmpty() ? null : v);
            repository.save(s);
        });
        // 提交后再刷新，避免读到未提交的值或回滚后的脏值
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    refresh();
                }
            });
        } else {
            refresh();
        }
    }

    /**
     * 启动时就读进内存：接入层在 Netty IO 线程上按键读设置（未登记策略），第一次读不能落到数据库上。
     */
    @PostConstruct
    void load() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("读取系统设置失败，暂用默认值：{}", e.toString());
        }
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void refresh() {
        Map<SettingKey, String> next = new EnumMap<>(SettingKey.class);
        repository.findAll().forEach(s -> SettingKey.ofCode(s.getSettingKey())
                .filter(k -> s.getSettingValue() != null)
                .ifPresent(k -> next.put(k, s.getSettingValue())));
        snapshot = Map.copyOf(next);
    }

    private Map<SettingKey, String> values() {
        Map<SettingKey, String> s = snapshot;
        if (s == null) {
            try {
                refresh();
            } catch (RuntimeException e) {
                // 数据库暂不可用时用默认值，下次再试
                log.warn("读取系统设置失败，暂用默认值：{}", e.toString());
                return Map.of();
            }
            s = snapshot;
        }
        return s;
    }

    /** 没有默认值的项：由使用方模块按自己的配置兜底，这里返回空。 */
    private String configured(SettingKey key) {
        return "";
    }
}
