package io.github.xiaowuiot.env.core.device;

import java.util.Optional;

/**
 * 数采仪档案目录（SPI）：接入层和互联模块通过它把 MN 对到档案。由平台模块实现，实现必须带缓存——
 * 每条上行报文都会调用。档案变更后实现方负责让缓存失效。
 */
public interface DeviceDirectory {

    /** 按 MN 查；未登记返回 {@link DeviceRef#unregistered(String)}，不会返回空。 */
    DeviceRef resolve(String mn);

    /** 按数采仪档案 ID 查。 */
    Optional<DeviceRef> findByDau(long dauId);

    /**
     * 档案（或密钥）在别处改过了：丢掉这个 MN 的缓存，下次按库里的重新加载。台账接口改完、事务提交后调用；
     * 没有缓存的实现忽略。分开部署的节点之间靠缓存的过期时间同步。
     */
    default void invalidate(String mn) {
    }

    /**
     * 台账里管理员改了这台的访问密码或密钥：以台账为准。接入层丢掉自己还没写进库的这一台的新密码、新密钥
     * （现场机改密码、换钥后内存里先换上、库还没写成功的），不再往库里写，再像 {@link #invalidate} 一样按库里的重新加载。
     * 台账接口改完、事务提交后调用；没有这类内存值的实现等同于 invalidate。
     */
    default void secretsOverridden(String mn) {
        invalidate(mn);
    }

    /** 没有平台模块时的兜底实现：所有数采仪都当作未登记。 */
    DeviceDirectory NONE = new DeviceDirectory() {
        @Override
        public DeviceRef resolve(String mn) {
            return DeviceRef.unregistered(mn);
        }

        @Override
        public Optional<DeviceRef> findByDau(long dauId) {
            return Optional.empty();
        }
    };
}
