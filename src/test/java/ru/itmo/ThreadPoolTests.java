package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import ru.itmo.impl.ThreadPoolImpl;

public class ThreadPoolTests {
    @Test
    void tests() throws LightExecutionException, InterruptedException {
        stressTest(3, 3, 1000);
        stressTest(1, 3, 1000);
        stressTest(10, 2, 1000);
    }

    void stressTest(int threadCount, int taskCount, int waitTime) throws LightExecutionException, InterruptedException {
        Supplier<Integer> wait2s = () -> {
            try {
                Thread.sleep(waitTime);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return waitTime;
        };

        try(ThreadPool pool = new ThreadPoolImpl(threadCount)) {
            long startTime = System.currentTimeMillis();
            List<LightFuture<Integer>> futures = new ArrayList<>(taskCount);
            for (int i = 0; i < taskCount; ++i) {
                futures.add(pool.submit(wait2s));
            }

            for (int i = 0; i < taskCount; ++i) {
                assert(futures.get(i).get() == waitTime);
            }

            long actualTime = (System.currentTimeMillis() - startTime) / 1000L;
            long expectedTime = (long) taskCount * waitTime / (1000L * Math.min(taskCount, threadCount));
            assert(expectedTime == actualTime);
        }
    }
}
