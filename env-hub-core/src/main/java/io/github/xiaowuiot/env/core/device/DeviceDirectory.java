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
