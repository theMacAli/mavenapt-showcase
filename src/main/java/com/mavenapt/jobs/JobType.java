package com.mavenapt.jobs;

/**
 * Every kind of background job. The lane decides which worker pool runs it
 * (and therefore how many run at once); maxAttempts bounds retries before the
 * job is marked DEAD.
 */
public enum JobType {
  /** Cut the chosen trailer clip from the private source video. */
  CUT_CLIP(JobLane.MEDIA, 3),
  /** Extract trailer frames, upload them and record them. */
  EXTRACT_FRAMES(JobLane.MEDIA, 3),
  /** Close upload sessions whose 7-day window has passed. */
  EXPIRE_UPLOADS(JobLane.HOUSEKEEPING, 1);

  private final JobLane lane;
  private final int maxAttempts;

  JobType(JobLane lane, int maxAttempts) {
    this.lane = lane;
    this.maxAttempts = maxAttempts;
  }

  public JobLane lane() {
    return lane;
  }

  public int maxAttempts() {
    return maxAttempts;
  }
}
