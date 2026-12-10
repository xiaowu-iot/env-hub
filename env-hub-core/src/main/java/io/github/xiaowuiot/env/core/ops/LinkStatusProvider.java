package io.github.xiaowuiot.env.core.ops;

import java.util.List;

/**
 * 模块提供自己的对外链路状态（平台监控页面汇总）。实现要快（只读内存里的运行时状态），不要在这里发起网络请求。
 */
@FunctionalInterface
public interface LinkStatusProvider {

    List<LinkStatus> links();
}
