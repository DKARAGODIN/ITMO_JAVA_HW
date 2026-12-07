package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public final class ThreadPoolImpl implements ThreadPool {

    private final Thread[] threads;
    private ArrayDeque<Task<?>> queue = new ArrayDeque<>();
    private boolean stopped;

    private ThreadPoolImpl(int numOfThreads) {
        threads = new Thread[numOfThreads];
        for (int i = 0; i < numOfThreads; i++) {
            threads[i] = new Thread(this::workerLoop);
        }
    }

    public static ThreadPoolImpl create(int numOfThreads) {
        if (numOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        ThreadPoolImpl pool = new ThreadPoolImpl(numOfThreads);
        pool.startThreads();
        return pool;
    }

    private void startThreads() {
        for (Thread thread : threads) {
            thread.start();
        }
    }

    private void workerLoop() {
        while (true) {
            Task<?> task;
            synchronized (this) {
                while (queue.isEmpty() && !stopped) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        //прерывание приходит только от shutdown,
                        // он уже выставил stopped, а условие цикла перепроверится.
                    }
                }
                if (stopped) {
                    return;
                }
                task = queue.removeFirst();
            }
            task.run();
        }
    }

    void enqueue(Task<?> task) {
        boolean rejected;
        synchronized (this) {
            rejected = stopped;
            if (!rejected) {
                queue.add(task);
                notifyAll();
            }
        }
        if (rejected) {
            task.cancel("Thread pool is stopped");
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        LightFutureImpl<R> future = new LightFutureImpl<>(this::enqueue);
        Task<R> task = new Task<>(supplier, future);
        enqueue(task);
        return future;
    }

    @Override
    public void shutdown() {
        // TODO 3: под монитором: флаг, interrupt, отмена очереди; вне монитора: join
        List<Task<?>> tasks = new ArrayList<>();
        synchronized (this) {
            if (!stopped) {
                stopped = true;
                for (Thread thread : threads) {
                    thread.interrupt();
                }
                tasks = new ArrayList<>(queue);
                queue.clear();
                notifyAll();
            }
        }
        for (Task<?> task : tasks) {
            task.cancel("Task is stopped");
        }

        for (Thread thread : threads) {
            if (thread != Thread.currentThread()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override
    public int getNumberOfThreads() {
        return threads.length;
    }

    static final class Task<R> {
        private final Supplier<? extends R> supplier;
        private final LightFutureImpl<R> future;

        public Task(Supplier<? extends R> sup, LightFutureImpl<R> fut) {
            supplier = sup;
            future = fut;
        }

        public void run() {
            R result = null;
            Throwable error = null;
            try {
                result = supplier.get();
            } catch (Throwable e) {
                error = e;
            }

            if (error != null) {
                future.complete(null, new LightExecutionException(error));
            } else if (result == null) {
                future.complete(null, new LightExecutionException("Supplier returned null"));
            } else {
                future.complete(result, null);
            }
        }

        public void cancel(String msg) {
            future.complete(null, new LightExecutionException(msg));
        }
    }
}
