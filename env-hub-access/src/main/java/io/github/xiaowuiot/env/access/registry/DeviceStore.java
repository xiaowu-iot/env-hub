package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * 接入层的数采仪登记（core {@link DeviceDirectory} 的实现）：按 MN 查档案、密码和加密要求，未登记和待激活设备的记录。
 * <ul>
 *   <li>{@link JdbcDeviceStore}：读写数据库台账（带缓存），正常部署用这个</li>
 *   <li>{@link DeviceRegistry}：内存实现，测试和没有数据库的场景用</li>
 * </ul>
 * 每条上行报文都会查：{@link #find} 在 Netty IO 线程上只读内存，没加载过的先当没查到、后台加载（{@link #known} 为 false），
 * 由 {@link ProfileGate} 把这条连接的报文挂起到加载完；在别的线程上没命中会等加载完。
 */
public interface DeviceStore extends DeviceDirectory {

    /**
     * 未登记设备列表最多记多少个 MN：未登记的报文不校验密码，换着 MN 一直发的话列表会无限增长
     */
    int MAX_PENDING = 10_000;

    Optional<DeviceProfile> find(String mn);

    /**
     * 这个 MN 的档案在内存里已经有确定的结果（登记了或者确定没登记）。IO 线程上 {@link #find} 为空、这里又是 false 时，
     * 只是还没查到，不能当成"没登记"处理（比如自动建档）。
     */
    default boolean known(String mn) {
        return true;
    }

    /** 后台加载这个 MN 的档案（已有的不重复加载），完成后 {@link #known} 为 true。 */
    default CompletableFuture<?> prefetch(String mn) {
        return CompletableFuture.completedFuture(null);
    }

    /** 登记的数采仪数量。 */
    int count();

    /** 某些组织（按所在站点的组织；没挂站点的组织为空）下登记的数采仪数量，受限用户的概况用。 */
    int count(Predicate<Long> orgFilter);

    /** 加密要求；没登记按 OPTIONAL（只有像密文时才试解密）。 */
    default EncryptMode encryptMode(String mn) {
        return find(mn).map(DeviceProfile::encrypt).orElse(EncryptMode.OPTIONAL);
    }

    /** 记下识别到的协议版本。 */
    void detected(String mn, String version);

    /**
     * 登记或覆盖一台数采仪（自动建档、联网激活、配置预登记），返回档案。已有的保留 ID、识别到的版本。
     */
    DeviceProfile register(Registration registration);

    /** 台账里按「自动建档」建的数采仪大约有多少台（IO 线程上调用，只读内存），自动建档的总量上限用。 */
    default int autoCreatedCount() {
        return 0;
    }

    /** 按「自动建档」策略登记一台（IO 线程上调用：实现不能等数据库）。 */
    default DeviceProfile autoCreate(String mn, String password) {
        return register(Registration.of(mn, password, null, null, true));
    }

    /**
     * 现场机的访问密码改好了（1072 执行成功）：内存里马上换成新密码，后面的报文按新密码校验。数据库实现自己写库
     * （失败按退避重试，写成功前新密码钉在内存里），平台也会更新台账后失效缓存，
     * 再读以库里的为准。在 IO 线程上调用，不能等数据库。
     */
    default void passwordChanged(String mn, String password) {
    }

    /** 把档案恢复成之前的样子（赋码失败回滚用）。 */
    void restore(DeviceProfile previous);

    /** 删除登记（赋码失败、原来没有这个 MN 时回滚用）。 */
    boolean remove(String mn);

    /** 这个 MN 能不能记进未登记列表：已经在列表里，或者列表还没满。 */
    boolean acceptsUnknown(String mn);

    /**
     * 未登记的数采仪又发来一条报文：记进列表（列表满了、又是新 MN 时不记，返回 false）。
     *
     * @param lastFrame 最近一帧原文，没有为空
     * @return true 表示第一次见到（调用方发事件）
     */
    boolean seenUnknown(String mn, String remoteAddress, String policy, String lastFrame);

    /** 未登记的数采仪，按首次出现时间排。 */
    List<PendingDevice> pending();

    /**
     * 2025 数采仪发来 1001（MN 为空）：记进待激活列表，同一硬件序号更新原记录。
     *
     * @return false 表示列表满了、这个新的硬件序号没有记
     */
    default boolean activationRequested(CommandGateway.ActivationCandidate candidate) {
        return true;
    }

    /** 赋码执行成功：档案记下硬件信息、激活时间，待激活记录标为已登记。 */
    default void activated(String mn, CommandGateway.ActivationCandidate candidate) {
    }

    /**
     * 一次登记。
     *
     * @param password 访问密码，空表示不校验
     * @param siteId   挂到哪个站点，空表示不改（新建时不挂）
     * @param siteName 站点名称（内存实现用；数据库实现按站点表查）
     * @param auto     按「自动建档」策略建的
     * @param status   空表示 ACTIVE
     */
    record Registration(String mn, String password, EncryptMode encrypt, Long siteId, String siteName, boolean auto,
                        DauStatus status) {

        public static Registration of(String mn, String password, EncryptMode encrypt, String siteName, boolean auto) {
            return new Registration(mn, password, encrypt, null, siteName, auto, DauStatus.ACTIVE);
        }

        @Override
        public String toString() {
            return "Registration[mn=" + mn + ", encrypt=" + encrypt + ", siteId=" + siteId + ", auto=" + auto
                    + ", status=" + status + "]";
        }
    }
}
