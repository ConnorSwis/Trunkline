package dev.trunkline.mod.persist;

import dev.trunkline.mod.TrunklineMod;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The one writer thread of a server. Jobs run in the order of their last submission; a newer job for the same key
 * takes the place of one still waiting. The thread starts with the first job and sleeps while there is none.
 *
 * <p>Owner: storage.
 */
final class SaveQueue {
    /** One piece of file work. */
    interface Job {
        void run() throws Exception;
    }

    private record Entry(Job job, List<Consumer<Boolean>> done) {
    }

    private final LinkedHashMap<Object, Entry> pending = new LinkedHashMap<>();
    private Thread thread;
    private Object busy;
    private boolean closed;
    private boolean async = true;

    /** With false, {@link #submit} runs on the caller's thread ({@code storage.asyncSaves}). */
    void async(boolean on) {
        if (!on) drain();
        synchronized (this) {
            async = on;
        }
    }

    /** {@code done} is told whether the job succeeded, on the thread which ran it. */
    void submit(Object key, Job job, Consumer<Boolean> done) {
        synchronized (this) {
            if (async && !closed) {
                var replaced = pending.remove(key);
                var told = replaced == null ? new ArrayList<Consumer<Boolean>>() : replaced.done();
                if (done != null) told.add(done);
                pending.put(key, new Entry(job, told));
                if (thread == null) {
                    thread = new Thread(this::work, "trunkline-store");
                    thread.setDaemon(true);
                    thread.start();
                }
                notifyAll();
                return;
            }
        }
        boolean ok = run(key, job);
        if (done != null) done.accept(ok);
    }

    /** Submits and waits: true means it succeeded, after everything submitted before it. */
    boolean runNow(Object key, Job job) {
        var result = new CompletableFuture<Boolean>();
        submit(key, job, result::complete);
        return result.join();
    }

    /** Waits until no job for {@code key} is waiting or running. */
    void await(Object key) {
        waitWhile(() -> pending.containsKey(key) || key.equals(busy));
    }

    /** Waits until there is nothing to do. */
    void drain() {
        waitWhile(() -> !pending.isEmpty() || busy != null);
    }

    private interface Condition {
        boolean holds();
    }

    private synchronized void waitWhile(Condition condition) {
        boolean interrupted = false;
        while (condition.holds() && thread != null && thread.isAlive()) {
            try {
                wait(100);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    synchronized int size() {
        return pending.size() + (busy == null ? 0 : 1);
    }

    /** Finishes what is waiting and ends the thread; later jobs run on the caller's thread. */
    void close() {
        drain();
        Thread ending;
        synchronized (this) {
            closed = true;
            ending = thread;
            notifyAll();
        }
        if (ending == null) return;
        try {
            ending.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean run(Object key, Job job) {
        try {
            job.run();
            return true;
        } catch (Throwable e) {
            // Also errors: a waiting caller must be told, and the thread must go on.
            TrunklineMod.LOG.error("Trunkline could not finish the file work for {}", key, e);
            return false;
        }
    }

    private void work() {
        while (true) {
            Object key;
            Entry entry;
            synchronized (this) {
                while (pending.isEmpty()) {
                    if (closed) return;
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        // Nothing interrupts this thread on purpose; what is waiting is still written.
                    }
                }
                var first = pending.entrySet().iterator().next();
                key = first.getKey();
                entry = first.getValue();
                pending.remove(key);
                busy = key;
            }
            boolean ok = run(key, entry.job());
            for (var done : entry.done()) done.accept(ok);
            synchronized (this) {
                busy = null;
                notifyAll();
            }
        }
    }
}
