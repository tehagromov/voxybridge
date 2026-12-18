package com.gtnewhorizons.voxyangelica.common.thread;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.util.Pair;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

//Holds a per-thread execution context (e.g. scratch buffers) that is cleaned up on executor shutdown
public class PerThreadContextExecutor {
    private final ConcurrentHashMap<Thread, Pair<Runnable, Runnable>> contexts = new ConcurrentHashMap<>();
    private final Supplier<Pair<Runnable, Runnable>> contextFactory;
    private final Consumer<Exception> exceptionHandler;

    private final AtomicInteger currentRunning = new AtomicInteger();
    private volatile boolean isLive = true;

    public PerThreadContextExecutor(Supplier<Pair<Runnable, Runnable>> ctxFactory, Consumer<Exception> exceptionHandler) {
        this.contextFactory = ctxFactory;
        this.exceptionHandler = exceptionHandler;
    }

    boolean run() {
        this.currentRunning.incrementAndGet();
        if (!this.isLive) {
            this.currentRunning.decrementAndGet();
            this.exceptionHandler.accept(new IllegalStateException("Executor is in shutdown"));
            return false;
        }
        var ctx = this.contexts.computeIfAbsent(Thread.currentThread(), (thread) -> this.contextFactory.get());
        try {
            ctx.left().run();
        } catch (Exception e) {
            this.exceptionHandler.accept(e);
        }
        this.currentRunning.decrementAndGet();
        return true;
    }

    public void shutdown() {
        if (!this.isLive) {
            throw new IllegalStateException("Tried shutting down a executor twice");
        }
        this.isLive = false;
        while (this.currentRunning.get() != 0) {
            Thread.yield();
        }
        for (var entry : this.contexts.entrySet()) {
            try {
                entry.getValue().right().run();
            } catch (Exception e) {
                this.exceptionHandler.accept(e);
            }
        }
        this.contexts.clear();
    }

    public boolean isLive() {
        return this.isLive;
    }

    private static void inner(PerThreadContextExecutor s) {
        Thread[] t = new Thread[1 << 8];
        java.util.Random r = new java.util.Random(19874396);
        for (int i = 0; i < t.length; i++) {
            long rs = r.nextLong();
            t[i] = new Thread(() -> {
                s.run();
                java.util.Random lr = new java.util.Random(rs);
                while (lr.nextFloat() < 0.9) {
                    s.run();
                    try {
                        Thread.sleep((long) (100 * lr.nextFloat()));
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            });
            t[i].start();
        }
        for (var tt : t) {
            try {
                tt.join();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static void main(String[] args) {
        AtomicInteger cc = new AtomicInteger();
        var s = new PerThreadContextExecutor(() -> {
            java.util.concurrent.atomic.AtomicBoolean cleaned = new java.util.concurrent.atomic.AtomicBoolean();
            int[] a = new int[1];
            return new Pair<>(() -> {
                if (cleaned.get()) {
                    System.err.println("TRIED EXECUTING CLEANED CTX");
                } else {
                    a[0]++;
                }
            }, () -> {
                if (cleaned.getAndSet(true)) {
                    System.err.println("TRIED DOUBLE CLEANING A VALUE");
                } else {
                    System.out.println("Cleaned ref, exec: " + a[0]);
                    cc.incrementAndGet();
                }
            });
        }, e -> Logger.error("Executor had the following exception", e));
        inner(s);
        s.shutdown();
        System.err.println(cc.get());
    }
}