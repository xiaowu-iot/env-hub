package io.github.xiaowuiot.env.access.store;

import io.netty.util.concurrent.FastThreadLocalThread;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Netty IO 线程上不能等数据库：一个 EventLoop 带着很多连接，卡住一个线程，这个线程上的连接全部停摆。
 * 接入层的缓存在 IO 线程上只读内存、没命中就后台加载；在别的线程（接口、定时任务、写库线程）上没命中可以等加载完。
 */
public final class IoThreads {

    /** 非 IO 线程等缓存加载最多等多久 */
    private static final long WAIT_SECONDS = 10;

    private IoThreads() {
    }

    /** 当前是不是 Netty 的 IO 线程（EventLoop 的线程都是 FastThreadLocalThread）。 */
    public static boolean current() {
        return Thread.currentThread() instanceof FastThreadLocalThread;
    }

    /** 在非 IO 线程上等一个加载结果；超时、出错返回 fallback。 */
    public static <T> T await(CompletableFuture<T> f, T fallback) {
        try {
            return f.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback;
        } catch (ExecutionException | TimeoutException e) {
            return fallback;
        }
    }
}
