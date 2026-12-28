package org.ctc.admin.service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Interrupts the current thread when it is still at work after the limit, and again every second until this is closed.
 * Playwright opens a page without a timeout and waits forever when the browser dies meanwhile; every wait it adds while
 * it closes the dead browser needs an interrupt of its own.
 */
final class RenderDeadline implements AutoCloseable {

	private static final long PAUSE = TimeUnit.SECONDS.toNanos(1);

	private final Thread rendering = Thread.currentThread();
	private final ReentrantLock lock = new ReentrantLock();
	private final Condition closing = lock.newCondition();
	private boolean closed;
	private boolean passed;

	private RenderDeadline() {
	}

	static RenderDeadline after(Duration limit) {
		var deadline = new RenderDeadline();
		long end = System.nanoTime() + limit.toNanos();
		Thread.ofPlatform().daemon().name("render-deadline").start(() -> deadline.watch(end));
		return deadline;
	}

	private void watch(long end) {
		lock.lock();
		try {
			long left = end - System.nanoTime();
			while (!closed) {
				if (left > 0) {
					left = closing.awaitNanos(left);
				} else {
					passed = true;
					rendering.interrupt();
					left = PAUSE;
				}
			}
		} catch (InterruptedException shutdown) {
			Thread.currentThread().interrupt();
		} finally {
			lock.unlock();
		}
	}

	/** Leaves no interrupt of its own behind. */
	@Override
	public void close() {
		lock.lock();
		try {
			closed = true;
			closing.signal();
			if (passed) Thread.interrupted();
		} finally {
			lock.unlock();
		}
	}
}
