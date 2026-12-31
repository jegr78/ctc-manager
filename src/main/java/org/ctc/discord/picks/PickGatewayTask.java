package org.ctc.discord.picks;

/** Work for the Gateway pool; exactly one of the two runs, {@code discarded} when the pool stops before its turn. */
record PickGatewayTask(Runnable work, Runnable discarded) implements Runnable {
    @Override public void run() { work.run(); }
}
