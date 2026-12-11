package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.i18n.Messages;

import java.util.Objects;

/**
 * 内置的默认组织（初始数据里 ID 为 1 的根组织）。库里存的是中文种子名称；没改过名时，接口按当前语言显示
 * （英文界面显示「Default organization」）。改过名的按改后的名称原样显示，不翻译。
 */
public final class DefaultOrg {

    public static final long ID = 1L;
    /** 初始数据里的名称 */
    public static final String SEED_NAME = "默认组织";
    private static final String KEY = "platform.org.defaultName";

    private DefaultOrg() {
    }

    /** 给界面、接口显示的组织名称。 */
    public static String displayName(Long orgId, String storedName) {
        return isSeed(orgId, storedName) ? Messages.get(KEY) : storedName;
    }

    /**
     * 表单提交的名称要存库时：内置组织还是种子名称、提交的又正好是它在某种语言下的显示名（英文界面原样保存），
     * 存回种子名称，不把翻译写进库里。
     */
    public static String storedName(long orgId, String currentStored, String submitted) {
        if (isSeed(orgId, currentStored) && submitted != null
                && (submitted.equals(Messages.get(Messages.ENGLISH, KEY))
                || submitted.equals(Messages.get(Messages.CHINESE, KEY)))) {
            return SEED_NAME;
        }
        return submitted;
    }

    private static boolean isSeed(Long orgId, String storedName) {
        return orgId != null && orgId == ID && Objects.equals(SEED_NAME, storedName);
    }
}
