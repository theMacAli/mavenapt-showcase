package com.mavenapt.jobs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mavenapt.entity.T_JOB;
import com.mavenapt.exception.InvalidRequestException;
import com.mavenapt.repository.JobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs jobs. Enabled with jobs.worker.enabled (default true, so a single local
 * process does everything; in production the API container sets it to false
 * and a separate worker container runs this same image with it on).
 *
 * <p>This is the one place where job errors are handled: every attempt is
 * logged with jobId/jobType/videoId in the MDC, timed, and either marked
 * SUCCEEDED, scheduled for retry with exponential backoff, or marked DEAD
 * (after which the handler's onDead hook runs).
 */
@Component
@ConditionalOnProperty(name = "jobs.worker.enabled", havingValue = "true", matchIfMissing = true)
public class JobWorker {
  private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
  private static final int MAX_ERROR_LENGTH = 4000;

  @Autowired
  private JobStore jobStore;

  @Autowired
  private JobRepository jobRepository;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private MeterRegistry meterRegistry;

  @Autowired
  private List<JobHandler<?>> handlerBeans;

  @Value("${jobs.lease:PT2M}")
  private Duration lease;

  @Value("${jobs.retry.baseDelay:PT30S}")
  private Duration retryBaseDelay;

  @Value("${jobs.retry.maxDelay:PT30M}")
  private Duration retryMaxDelay;

  @Value("${jobs.workDir:${java.io.tmpdir}/mavenapt-jobs}")
  private String workDirRoot;

  @Value("${jobs.lanes.media:1}")
  private int mediaThreads;

  /** Separate from media so encoding a film never holds up trailer clips and frames. */
  @Value("${jobs.lanes.transcode:1}")
  private int transcodeThreads;

  @Value("${jobs.lanes.chain:1}")
  private int chainThreads;

  @Value("${jobs.lanes.housekeeping:1}")
  private int housekeepingThreads;

  private final String workerId = buildWorkerId();
  private final Map<JobType, JobHandler<?>> handlers = new EnumMap<>(JobType.class);
  private final Map<JobLane, Lane> lanes = new EnumMap<>(JobLane.class);
  private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(
    r -> new Thread(r, "job-heartbeat")
  );
  private volatile boolean shuttingDown = false;

  private record Lane(ExecutorService executor, int capacity, AtomicInteger active) {}

  @PostConstruct
  void start() throws IOException {
    for (JobHandler<?> handler : handlerBeans) {
      if (handlers.put(handler.type(), handler) != null) {
        throw new IllegalStateException("Two handlers for job type " + handler.type());
      }
    }
    for (JobType type : JobType.values()) {
      if (!handlers.containsKey(type)) {
        log.warn("No handler registered for job type {}", type);
      }
    }

    lanes.put(JobLane.MEDIA, newLane("media", mediaThreads));
    lanes.put(JobLane.TRANSCODE, newLane("transcode", transcodeThreads));
    lanes.put(JobLane.CHAIN, newLane("chain", chainThreads));
    lanes.put(JobLane.HOUSEKEEPING, newLane("housekeeping", housekeepingThreads));

    // Scratch space from a previous run of this container is never needed again.
    deleteRecursively(Paths.get(workDirRoot));
    Files.createDirectories(Paths.get(workDirRoot));
    log.info(
      "Job worker {} started (media={}, chain={}, housekeeping={}, lease={})",
      workerId,
      mediaThreads,
      chainThreads,
      housekeepingThreads,
      lease
    );
  }

  @Scheduled(fixedDelayString = "${jobs.pollIntervalMs:2000}", initialDelay = 5000)
  void poll() {
    if (shuttingDown) return;
    lanes.forEach(
      (laneName, lane) -> {
        int free = lane.capacity() - lane.active().get();
        if (free <= 0) return;
        List<Long> claimed;
        try {
          claimed = jobStore.claim(laneName, workerId, free, lease);
        } catch (RuntimeException e) {
          log.error("Could not claim {} jobs", laneName, e);
          return;
        }
        for (Long jobId : claimed) {
          lane.active().incrementAndGet();
          lane.executor().submit(
            () -> {
              try {
                run(jobId);
              } finally {
                lane.active().decrementAndGet();
              }
            }
          );
        }
      }
    );
  }

  @PreDestroy
  void stop() throws InterruptedException {
    shuttingDown = true;
    lanes.values().forEach(lane -> lane.executor().shutdownNow());
    for (Lane lane : lanes.values()) {
      lane.executor().awaitTermination(20, TimeUnit.SECONDS);
    }
    heartbeats.shutdownNow();
    int released = jobStore.releaseAll(workerId);
    if (released > 0) {
      log.info("Returned {} in-flight jobs to the queue on shutdown", released);
    }
  }

  private void run(long jobId) {
    T_JOB job = jobRepository.findById(jobId).orElse(null);
    if (job == null) return;

    MDC.put("jobId", String.valueOf(jobId));
    MDC.put("jobType", job.getType().name());
    if (job.getVideoId() != null) MDC.put("videoId", String.valueOf(job.getVideoId()));

    Timer.Sample sample = Timer.start(meterRegistry);
    Path workDir = Paths.get(workDirRoot, jobId + "-" + job.getAttempts());
    ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(
      () -> {
        if (!jobStore.heartbeat(jobId, workerId, lease)) {
          log.warn("Lost the lease on job {}", jobId);
        }
      },
      lease.toSeconds() / 3,
      lease.toSeconds() / 3,
      TimeUnit.SECONDS
    );

    String outcome = "dead";
    try {
      if (job.getAttempts() > job.getMaxAttempts()) {
        // Only reachable when workers keep dying mid-job and leases expire.
        throw new NonRetryableJobException(
          "Gave up after " + job.getMaxAttempts() + " interrupted attempts"
        );
      }
      log.info("Running {} job {} (attempt {}/{})", job.getType(), jobId, job.getAttempts(), job.getMaxAttempts());
      Files.createDirectories(workDir);
      execute(job, workDir);
      jobStore.succeed(jobId, workerId);
      outcome = "succeeded";
      log.info("{} job {} succeeded", job.getType(), jobId);
    } catch (Throwable error) {
      if (shuttingDown) {
        // Interrupted by shutdown; releaseAll() re-queues it without using an attempt.
        outcome = "interrupted";
      } else {
        outcome = handleFailure(job, error);
      }
    } finally {
      heartbeat.cancel(false);
      deleteRecursively(workDir);
      String type = job.getType().name();
      sample.stop(meterRegistry.timer("mavenapt.jobs.duration", "type", type, "outcome", outcome));
      meterRegistry.counter("mavenapt.jobs.completed", "type", type, "outcome", outcome).increment();
      MDC.clear();
    }
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private void execute(T_JOB job, Path workDir) throws Exception {
    JobHandler handler = handlers.get(job.getType());
    if (handler == null) {
      throw new NonRetryableJobException("No handler for job type " + job.getType());
    }
    Object payload = job.getPayload() == null
      ? null
      : objectMapper.readValue(job.getPayload(), handler.payloadType());
    handler.handle(
      payload,
      new JobContext(
        job.getId(),
        job.getType(),
        job.getVideoId(),
        job.getAttempts(),
        job.getMaxAttempts(),
        workDir
      )
    );
  }

  private String handleFailure(T_JOB job, Throwable error) {
    String message = describe(error);
    boolean retryable =
      !(error instanceof NonRetryableJobException) &&
      !(error instanceof InvalidRequestException) &&
      !(error instanceof Error && !(error instanceof OutOfMemoryError));

    if (retryable && job.getAttempts() < job.getMaxAttempts()) {
      Duration delay = backoff(job.getAttempts());
      if (jobStore.retryLater(job.getId(), workerId, Instant.now().plus(delay), message)) {
        log.warn(
          "{} job {} failed (attempt {}/{}), retrying in {}s: {}",
          job.getType(),
          job.getId(),
          job.getAttempts(),
          job.getMaxAttempts(),
          delay.toSeconds(),
          message,
          error
        );
      }
      return "retrying";
    }

    if (jobStore.dead(job.getId(), workerId, message)) {
      log.error("{} job {} is DEAD after {} attempt(s): {}", job.getType(), job.getId(), job.getAttempts(), message, error);
      notifyDead(job, message);
    }
    return "dead";
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private void notifyDead(T_JOB job, String reason) {
    JobHandler handler = handlers.get(job.getType());
    if (handler == null) return;
    try {
      Object payload = job.getPayload() == null
        ? null
        : objectMapper.readValue(job.getPayload(), handler.payloadType());
      handler.onDead(job, payload, reason);
    } catch (Exception e) {
      log.error("onDead hook failed for job {}", job.getId(), e);
    }
  }

  private Duration backoff(int attempt) {
    long base = retryBaseDelay.toMillis() * (1L << Math.min(attempt - 1, 16));
    long capped = Math.min(base, retryMaxDelay.toMillis());
    // +/-20% jitter so jobs that failed together do not retry together.
    long jitter = (long) (capped * 0.2 * (ThreadLocalRandom.current().nextDouble() * 2 - 1));
    return Duration.ofMillis(Math.max(1000, capped + jitter));
  }

  private static String describe(Throwable error) {
    Throwable root = error;
    while (root.getCause() != null && root.getCause() != root) root = root.getCause();
    String message = error.getClass().getSimpleName() + ": " + error.getMessage();
    if (root != error) {
      message += " (cause: " + root.getClass().getSimpleName() + ": " + root.getMessage() + ")";
    }
    return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
  }

  private static Lane newLane(String name, int threads) {
    int size = Math.max(1, threads);
    AtomicInteger counter = new AtomicInteger();
    ExecutorService executor = Executors.newFixedThreadPool(
      size,
      r -> new Thread(r, "job-" + name + "-" + counter.incrementAndGet())
    );
    return new Lane(executor, size, new AtomicInteger());
  }

  private static void deleteRecursively(Path path) {
    if (!Files.exists(path)) return;
    try (Stream<Path> paths = Files.walk(path)) {
      paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    } catch (IOException e) {
      log.warn("Could not delete {}", path, e);
    }
  }

  private static String buildWorkerId() {
    String host;
    try {
      host = InetAddress.getLocalHost().getHostName();
    } catch (IOException e) {
      host = "unknown";
    }
    String pid = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
    return host + ":" + pid + ":" + UUID.randomUUID().toString().substring(0, 8);
  }
}
