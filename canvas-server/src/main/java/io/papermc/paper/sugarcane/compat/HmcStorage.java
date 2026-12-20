package io.papermc.paper.sugarcane.compat;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One FIFO per enable. The reviewed SQLite implementation shares a single connection. */
final class HmcStorage {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(4096), Thread.ofPlatform().daemon().name("Sugarcane HMCCosmetics database").factory());
    private final Set<UUID> failedWrites = ConcurrentHashMap.newKeySet();
    private final Logger logger;

    HmcStorage(Logger logger) {
        this.logger = logger;
    }

    <T> CompletableFuture<T> read(UUID id, Supplier<T> query) {
        return CompletableFuture.supplyAsync(() -> {
            if (this.failedWrites.contains(id)) {
                throw new IllegalStateException("Previous cosmetics save failed for " + id + ". Check the database.");
            }
            return query.get();
        }, this.worker);
    }

    void write(UUID id, Runnable save) {
        try {
            this.worker.execute(() -> {
                try {
                    save.run();
                } catch (RuntimeException | Error ex) {
                    this.failedWrites.add(id);
                    this.logger.log(Level.SEVERE, "Could not save cosmetics for " + id, ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            this.failedWrites.add(id);
            this.logger.log(Level.SEVERE, "Cosmetics storage queue unavailable for " + id, ex);
        }
    }

    void shutdown(boolean stopping) {
        this.worker.shutdown();
        // A server stop may flush already captured SQL writes. Never block a running region on storage.
        if (!stopping) {
            if (!this.worker.isTerminated()) this.logger.warning("Cosmetics database still busy. Hot reload is unsupported.");
            return;
        }
        try {
            if (!this.worker.awaitTermination(5, TimeUnit.SECONDS)) {
                this.logger.severe("Timed out flushing the cosmetics database. Check saved data before restarting.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            this.logger.log(Level.SEVERE, "Interrupted while flushing the cosmetics database", ex);
        }
    }
}
