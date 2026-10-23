package com.mavenapt.jobs;

import com.mavenapt.entity.T_JOB;

/**
 * Executes one {@link JobType}. Handlers must be safe to run more than once
 * for the same payload: a job is retried after errors, and re-run if its
 * worker dies mid-way.
 *
 * <p>Throw any exception to fail the attempt; it is retried with backoff
 * until maxAttempts. Throw {@link NonRetryableJobException} when retrying
 * cannot help. Error handling, retries, logging and metrics live in
 * {@link JobWorker}, not in handlers.
 */
public interface JobHandler<P> {
  JobType type();

  Class<P> payloadType();

  void handle(P payload, JobContext context) throws Exception;

  /** Called once when the job is given up on (DEAD), e.g. to mark the video FAILED. */
  default void onDead(T_JOB job, P payload, String reason) {}

  /**
   * Called when a job is cancelled before it ran (by an admin, or replaced by
   * newer work), in the cancelling transaction, so state it set up (e.g. a
   * RUNNING flag) does not stay behind. Handlers check their token as usual:
   * work that was replaced is already superseded.
   */
  default void onCancelled(T_JOB job, P payload, String reason) {}
}
