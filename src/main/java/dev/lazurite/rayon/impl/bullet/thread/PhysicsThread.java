package dev.lazurite.rayon.impl.bullet.thread;

import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.entity.EntitySupplier;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.level.LevelSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.minecraft.world.level.Level;

import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;

/** Serializes all queued Bullet operations for the owning game session. */
public class PhysicsThread extends Thread implements Executor {
    private final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
    private final Executor parentExecutor;
    private final Thread parentThread;
    private final LevelSupplier levelSupplier;
    private final EntitySupplier entitySupplier;
    private boolean accepting = true;

    public volatile Throwable throwable;
    public volatile boolean running = true;

    public static Optional<PhysicsThread> getOptional(ReentrantBlockableEventLoop<? extends Runnable> executor) {
        return Optional.ofNullable(get(executor));
    }

    public static PhysicsThread get(ReentrantBlockableEventLoop<? extends Runnable> executor) {
        return Rayon.getThread(!(executor instanceof MinecraftServer));
    }

    public static PhysicsThread get(Level level) {
        return MinecraftSpace.get(level).getWorkerThread();
    }

    public PhysicsThread(Executor parentExecutor, Thread parentThread, LevelSupplier levelSupplier,
                         EntitySupplier entitySupplier, String name) {
        super(name);
        this.parentExecutor = parentExecutor;
        this.parentThread = parentThread;
        this.levelSupplier = levelSupplier;
        this.entitySupplier = entitySupplier;
        setDaemon(true);
        start();
    }

    @Override
    public void run() {
        try {
            while (running) {
                tasks.take().run();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable failure) {
            throwable = failure;
            Rayon.LOGGER.error("Rayon physics worker failed", failure);
        } finally {
            synchronized (this) {
                accepting = false;
                running = false;
                tasks.clear();
            }
        }
    }

    @Override
    public synchronized void execute(Runnable task) {
        if (!accepting) {
            throw new RejectedExecutionException("Rayon physics worker has stopped");
        }
        tasks.add(task);
    }

    public LevelSupplier getLevelSupplier() {
        return levelSupplier;
    }

    public EntitySupplier getEntitySupplier() {
        return entitySupplier;
    }

    public Executor getParentExecutor() {
        return parentExecutor;
    }

    public Thread getParentThread() {
        return parentThread;
    }

    /** Drain previously queued world cleanup before stopping the worker. */
    public void destroy() {
        synchronized (this) {
            if (accepting) {
                accepting = false;
                tasks.add(() -> running = false);
            }
        }
        if (Thread.currentThread() == this) {
            return;
        }
        try {
            join(5000);
            if (isAlive()) {
                Rayon.LOGGER.warn("Timed out stopping {}", getName());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

