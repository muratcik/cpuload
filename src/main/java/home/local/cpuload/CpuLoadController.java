package home.local.cpuload;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoints that burn CPU on purpose, to test CPU bottlenecks and CPU throttling.
 *
 * GET /cpu?ms=20
 *   One request uses about 20 ms of CPU time on one thread.
 *   More requests per second = more CPU. CPU use grows with the load.
 *
 * GET /cpu/burst?threads=4&ms=20
 *   One request uses 20 ms of CPU time on each of 4 threads, all at the same time.
 *   This creates short bursts. It shows throttling even when the average CPU use is low.
 *
 * Every response shows cpuMs (CPU time used per thread) and wallMs (real time the request took).
 * If wallMs is much bigger than cpuMs, the request waited for CPU:
 * the container was throttled, or the node's CPU was full.
 */
@RestController
@RequestMapping("/cpu")
public class CpuLoadController implements DisposableBean {

    private static final ThreadMXBean THREAD_MX = ManagementFactory.getThreadMXBean();
    private static final int MAX_MS = 2000;
    private static final int MAX_THREADS = 16;

    // One shared, fixed-size pool for /cpu/burst. It is never created per request, so threads can't leak.
    private final ExecutorService burstPool = Executors.newFixedThreadPool(MAX_THREADS, r -> {
        Thread t = new Thread(r, "cpu-burst");
        t.setDaemon(true);
        return t;
    });

    public record CpuResult(int threads, int cpuMs, long wallMs, String result) {
    }

    @GetMapping
    public CpuResult cpu(@RequestParam(defaultValue = "20") int ms) {
        int cpuMs = clamp(ms, 1, MAX_MS);
        long start = System.nanoTime();
        long result = burn(cpuMs);
        long wallMs = (System.nanoTime() - start) / 1_000_000;
        return new CpuResult(1, cpuMs, wallMs, Long.toHexString(result));
    }

    @GetMapping("/burst")
    public CpuResult burst(@RequestParam(defaultValue = "4") int threads,
                           @RequestParam(defaultValue = "20") int ms) throws Exception {
        int n = clamp(threads, 1, MAX_THREADS);
        int cpuMs = clamp(ms, 1, MAX_MS);
        long start = System.nanoTime();
        List<Future<Long>> futures = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            futures.add(burstPool.submit(() -> burn(cpuMs)));
        }
        long result = 0;
        for (Future<Long> f : futures) {
            result ^= f.get();
        }
        long wallMs = (System.nanoTime() - start) / 1_000_000;
        return new CpuResult(n, cpuMs, wallMs, Long.toHexString(result));
    }

    /**
     * Uses about cpuMs of CPU time on the current thread.
     * It counts CPU time, not real time. Time spent paused (throttled) or waiting for a CPU does not count,
     * so each call always does the same amount of work.
     */
    static long burn(int cpuMs) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        boolean cpuClock = THREAD_MX.isCurrentThreadCpuTimeSupported();
        long budget = cpuMs * 1_000_000L;
        long end = (cpuClock ? THREAD_MX.getCurrentThreadCpuTime() : System.nanoTime()) + budget;
        byte[] data = "cpuload".getBytes(StandardCharsets.UTF_8);
        while ((cpuClock ? THREAD_MX.getCurrentThreadCpuTime() : System.nanoTime()) < end) {
            for (int i = 0; i < 500; i++) {
                data = sha.digest(data);   // real work, so the JIT compiler can't remove the loop
            }
        }
        long result = 0;
        for (int i = 0; i < 8; i++) {
            result = (result << 8) | (data[i] & 0xff);
        }
        return result;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public void destroy() {
        burstPool.shutdownNow();
    }
}
