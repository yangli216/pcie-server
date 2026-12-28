package com.regionalai.floatingball.server.modules.ai.service;

import com.regionalai.floatingball.server.common.outbound.CancellableStreamingRequestFactory.Cancellation;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** One terminal decision; socket cancellation is independent of worker interruption. */
final class AiStreamLifecycle {
    final Cancellation connection = new Cancellation();
    private final AtomicBoolean terminal = new AtomicBoolean();
    private final SseEmitter emitter;
    private final Executor executor;
    private final Consumer<String> cancelledAudit;
    private volatile FutureTask<Void> task;
    private volatile Thread worker;

    AiStreamLifecycle(SseEmitter emitter, Executor executor, Consumer<String> cancelledAudit) {
        this.emitter = emitter;
        this.executor = executor;
        this.cancelledAudit = cancelledAudit;
        emitter.onTimeout(() -> cancel("timeout"));
        emitter.onError(error -> cancel("downstream"));
        emitter.onCompletion(() -> cancel("cancelled"));
    }

    void submit(Runnable action) {
        FutureTask<Void> pending = new FutureTask<Void>(() -> {
            worker = Thread.currentThread();
            if (!terminal.get()) action.run();
            return null;
        });
        task = pending;
        if (terminal.get()) pending.cancel(false);
        else {
            executor.execute(pending);
            if (terminal.get() && executor instanceof ThreadPoolExecutor) ((ThreadPoolExecutor) executor).remove(pending);
        }
    }

    boolean claimTerminal() { return terminal.compareAndSet(false, true); }
    boolean isTerminal() { return terminal.get(); }
    void release() { connection.cancel(); }

    void cancel(String kind) {
        if (!claimTerminal()) return;
        release();
        FutureTask<Void> pending = task;
        if (pending != null) {
            pending.cancel(Thread.currentThread() != worker);
            if (executor instanceof ThreadPoolExecutor) ((ThreadPoolExecutor) executor).remove(pending);
        }
        try { cancelledAudit.accept(kind); }
        finally { emitter.completeWithError(new IOException("AI stream " + kind)); }
    }

    void checkActive() {
        if (terminal.get()) throw new Stopped();
    }

    void send(String data) throws IOException {
        checkActive();
        try { emitter.send(SseEmitter.event().data(data)); }
        catch (IOException | IllegalStateException error) { cancel("downstream"); throw new Stopped(); }
    }

    static final class Stopped extends RuntimeException { }
}
