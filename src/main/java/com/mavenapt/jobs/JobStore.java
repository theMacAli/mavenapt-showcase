package com.mavenapt.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Lease-based state transitions on t_job, in plain SQL so each one is a single
 * atomic statement.
 *
 * <p>Every transition after the claim is guarded by {@code locked_by}: if a
 * worker stalls past its lease and another worker re-claims the job, the stale
 * worker's late updates match no rows and are ignored.
 */
@Component
public class JobStore {
  /**
   * Claims due jobs in one lane. Also re-claims RUNNING jobs whose lease
   * expired (their worker crashed or was killed), which is how work survives
   * restarts. SKIP LOCKED lets several workers poll the same table safely.
   */
  private static final String CLAIM_SQL =
    "UPDATE t_job SET status = 'RUNNING', locked_by = ?, " +
    "  locked_until = now() + (? * interval '1 second'), " +
    "  attempts = attempts + 1, started_at = now(), updated_at = now() " +
    "WHERE id IN (" +
    "  SELECT id FROM t_job WHERE lane = ? AND (" +
    "    (status IN ('QUEUED', 'RETRYING') AND run_at <= now())" +
    "    OR (status = 'RUNNING' AND locked_until < now()))" +
    "  ORDER BY priority DESC, run_at, id" +
    "  FOR UPDATE SKIP LOCKED LIMIT ?) " +
    "RETURNING id";

  @Autowired
  private JdbcTemplate jdbc;

  public List<Long> claim(JobLane lane, String workerId, int limit, Duration lease) {
    if (limit <= 0) return List.of();
    return jdbc.queryForList(
      CLAIM_SQL,
      Long.class,
      workerId,
      lease.toSeconds(),
      lane.name(),
      limit
    );
  }

  /** Extends the lease; false if this worker no longer owns the job. */
  public boolean heartbeat(long jobId, String workerId, Duration lease) {
    return (
      jdbc.update(
        "UPDATE t_job SET locked_until = now() + (? * interval '1 second'), updated_at = now() " +
        "WHERE id = ? AND locked_by = ? AND status = 'RUNNING'",
        lease.toSeconds(),
        jobId,
        workerId
      ) ==
      1
    );
  }

  public boolean succeed(long jobId, String workerId) {
    return finish(jobId, workerId, "SUCCEEDED", null);
  }

  public boolean dead(long jobId, String workerId, String error) {
    return finish(jobId, workerId, "DEAD", error);
  }

  /** Releases the job back to the queue to run again at {@code runAt}. */
  public boolean retryLater(long jobId, String workerId, Instant runAt, String error) {
    return (
      jdbc.update(
        "UPDATE t_job SET status = 'RETRYING', run_at = ?, last_error = ?, " +
        "  locked_by = NULL, locked_until = NULL, updated_at = now() " +
        "WHERE id = ? AND locked_by = ? AND status = 'RUNNING'",
        java.sql.Timestamp.from(runAt),
        error,
        jobId,
        workerId
      ) ==
      1
    );
  }

  /**
   * Returns jobs held by a worker that is shutting down to the queue right
   * away, instead of waiting for their leases to expire.
   */
  public int releaseAll(String workerId) {
    return jdbc.update(
      "UPDATE t_job SET status = 'QUEUED', attempts = GREATEST(attempts - 1, 0), " +
      "  locked_by = NULL, locked_until = NULL, run_at = now(), updated_at = now() " +
      "WHERE locked_by = ? AND status = 'RUNNING'",
      workerId
    );
  }

  private boolean finish(long jobId, String workerId, String status, String error) {
    // Clearing dedupe_key frees the key for the next job of the same work.
    return (
      jdbc.update(
        "UPDATE t_job SET status = ?, last_error = COALESCE(?, last_error), " +
        "  locked_by = NULL, locked_until = NULL, dedupe_key = NULL, " +
        "  finished_at = now(), updated_at = now() " +
        "WHERE id = ? AND locked_by = ? AND status = 'RUNNING'",
        status,
        error,
        jobId,
        workerId
      ) ==
      1
    );
  }
}
