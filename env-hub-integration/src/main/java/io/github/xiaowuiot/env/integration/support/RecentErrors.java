package io.github.xiaowuiot.env.integration.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 最近 N 条错误的环形记录，给页面上的「最近失败明细」用，不落库。
 */
public final class RecentErrors {

    /**
     * @param time    发生时间
     * @param subject 关联对象：消息 ID、MN……
     * @param message 错误说明
     */
    public record Entry(Instant time, String subject, String message) {
    }

    private final int capacity;
    private final ArrayDeque<Entry> entries;
    private final ReentrantLock lock = new ReentrantLock();

    public RecentErrors(int capacity) {
        this.capacity = Math.max(1, capacity);
        this.entries = new ArrayDeque<>(this.capacity);
    }

    public void add(Instant time, String subject, String message) {
        lock.lock();
        try {
            if (entries.size() == capacity) {
                entries.pollFirst();
            }
            entries.addLast(new Entry(time, subject, message));
        } finally {
            lock.unlock();
        }
    }

    /** 新的在前。 */
    public List<Entry> list() {
        lock.lock();
        try {
            return new ArrayList<>(entries).reversed();
        } finally {
            lock.unlock();
        }
    }
}
