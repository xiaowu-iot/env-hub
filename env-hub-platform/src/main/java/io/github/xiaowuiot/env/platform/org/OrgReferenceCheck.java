package io.github.xiaowuiot.env.platform.org;

/**
 * 删除组织前的引用检查。用户、站点、通知配置各自注册一个；以后加了挂在组织下的数据再加一个实现即可。
 */
public interface OrgReferenceCheck {

    /** 被引用时的说明，如「用户」「站点」。 */
    String label();

    boolean referenced(long orgId);
}
