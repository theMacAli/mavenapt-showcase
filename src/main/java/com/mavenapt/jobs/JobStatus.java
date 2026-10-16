package com.mavenapt.jobs;

public enum JobStatus {
  /** Waiting to run (run_at may be in the future for delayed jobs). */
  QUEUED,
  /** Claimed by a worker that holds a lease (locked_until). */
  RUNNING,
  /** Failed; will run again at run_at. */
  RETRYING,
  SUCCEEDED,
  /** Failed permanently: out of attempts or a non-retryable error. */
  DEAD,
  CANCELLED;

  public boolean isActive() {
    return this == QUEUED || this == RUNNING || this == RETRYING;
  }
}
