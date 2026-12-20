package io.github.hh112ux.platform.runtime;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.stereotype.Service;

@Service
public class QuotaService {

    private final Semaphore admission;

    public QuotaService(RuntimeProperties properties) {
        admission = new Semaphore(properties.maximumParallelRuns(), true);
    }

    public Reservation reserve(Duration deadline) {
        // Wait briefly outside a transaction so simultaneous retries can observe the winner's commit.
        long waitMillis = Math.min(1000L, deadline.toMillis());
        try {
            if (admission.tryAcquire(waitMillis, TimeUnit.MILLISECONDS)) {
                return new Reservation();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("REQUEST_INTERRUPTED", "Admission was interrupted.");
        }
        throw ApiException.unavailable("ADMISSION_UNAVAILABLE", "The admission pool is at capacity.");
    }

    public final class Reservation implements AutoCloseable {
        private boolean released;

        private Reservation() {
        }

        @Override
        public synchronized void close() {
            if (!released) {
                released = true;
                admission.release();
            }
        }
    }
}
