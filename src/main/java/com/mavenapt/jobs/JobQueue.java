package com.mavenapt.jobs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mavenapt.entity.T_JOB;
import com.mavenapt.exception.InvalidRequestException;
import com.mavenapt.exception.ResourceNotFoundException;
import com.mavenapt.repository.JobRepository;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Adds, cancels and retries jobs. Runs in API and worker processes alike. */
@Service
public class JobQueue {
  private static final Logger log = LoggerFactory.getLogger(JobQueue.class);
  private static final Set<JobStatus> ACTIVE = EnumSet.of(
    JobStatus.QUEUED,
    JobStatus.RUNNING,
    JobStatus.RETRYING
  );
  private static final Set<JobStatus> WAITING = EnumSet.of(
    JobStatus.QUEUED,
    JobStatus.RETRYING
  );

  @Autowired
  private JobRepository jobRepository;

  @Autowired
  private ObjectMapper objectMapper;

  /** Handlers are looked up when needed: several of them use this queue themselves. */
  @Autowired
  private ApplicationContext applicationContext;

  /**
   * Enqueues a job. If {@code dedupeKey} is set and an active job already has
   * it, that job is returned instead (so a double click or a retried request
   * does not queue the same work twice).
   */
  @Transactional
  public T_JOB enqueue(JobType type, Object payload, Long videoId, String dedupeKey) {
    if (dedupeKey != null) {
      List<T_JOB> existing = jobRepository.findByDedupeKeyAndStatusIn(dedupeKey, ACTIVE);
      if (!existing.isEmpty()) return existing.get(0);
    }

    Instant now = Instant.now();
    T_JOB job = new T_JOB();
    job.setType(type);
    job.setLane(type.lane());
    job.setStatus(JobStatus.QUEUED);
    job.setPayload(toJson(payload));
    job.setVideoId(videoId);
    job.setDedupeKey(dedupeKey);
    job.setMaxAttempts(type.maxAttempts());
    job.setRunAt(now);
    job.setCreatedAt(now);
    job.setUpdatedAt(now);
    job = jobRepository.save(job);
    log.info("Enqueued {} job {} (video {})", type, job.getId(), videoId);
    return job;
  }

  /**
   * Cancels jobs for {@code dedupeKey} that have not started. Running jobs are
   * left to finish; handlers check that their work is still current before
   * writing results (see TrailerPipeline's trailer token).
   */
  @Transactional
  public int cancelWaiting(String dedupeKey, String reason) {
    List<T_JOB> jobs = jobRepository.findByDedupeKeyAndStatusIn(dedupeKey, ACTIVE);
    int cancelled = 0;
    for (T_JOB job : jobs) {
      if (WAITING.contains(job.getStatus())) {
        markCancelled(job, reason);
        cancelled++;
      } else {
        // Free the key so the replacement job can be enqueued.
        job.setDedupeKey(null);
        job.setUpdatedAt(Instant.now());
        jobRepository.save(job);
      }
    }
    return cancelled;
  }

  @Transactional
  public T_JOB cancel(long jobId) {
    T_JOB job = require(jobId);
    if (!WAITING.contains(job.getStatus())) {
      throw new InvalidRequestException(
        "Only queued or retrying jobs can be cancelled (job is " + job.getStatus() + ")"
      );
    }
    markCancelled(job, "Cancelled by admin");
    return job;
  }

  /** Runs a DEAD or CANCELLED job again with a fresh set of attempts. */
  @Transactional
  public T_JOB retry(long jobId) {
    T_JOB job = require(jobId);
    if (job.getStatus() != JobStatus.DEAD && job.getStatus() != JobStatus.CANCELLED) {
      throw new InvalidRequestException(
        "Only dead or cancelled jobs can be retried (job is " + job.getStatus() + ")"
      );
    }
    Instant now = Instant.now();
    job.setStatus(JobStatus.QUEUED);
    job.setAttempts(0);
    job.setRunAt(now);
    job.setFinishedAt(null);
    job.setUpdatedAt(now);
    log.info("Job {} ({}) re-queued", jobId, job.getType());
    return jobRepository.save(job);
  }

  /** Whether a job with this dedupe key is queued, running or waiting to retry. */
  public boolean hasActive(String dedupeKey) {
    return !jobRepository.findByDedupeKeyAndStatusIn(dedupeKey, ACTIVE).isEmpty();
  }

  public T_JOB require(long jobId) {
    return jobRepository
      .findById(jobId)
      .orElseThrow(() -> new ResourceNotFoundException("Job not found: " + jobId));
  }

  private void markCancelled(T_JOB job, String reason) {
    Instant now = Instant.now();
    job.setStatus(JobStatus.CANCELLED);
    job.setDedupeKey(null);
    job.setLastError(reason);
    job.setFinishedAt(now);
    job.setUpdatedAt(now);
    jobRepository.save(job);
    runCancelHook(job, reason);
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private void runCancelHook(T_JOB job, String reason) {
    for (JobHandler handler : applicationContext.getBeansOfType(JobHandler.class).values()) {
      if (handler.type() != job.getType()) continue;
      try {
        Object payload = job.getPayload() == null
          ? null
          : objectMapper.readValue(job.getPayload(), handler.payloadType());
        handler.onCancelled(job, payload, reason);
      } catch (JsonProcessingException e) {
        log.error("Could not read payload of cancelled job {}", job.getId(), e);
      }
    }
  }

  private String toJson(Object payload) {
    try {
      return payload == null ? null : objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Job payload is not serializable", e);
    }
  }
}
