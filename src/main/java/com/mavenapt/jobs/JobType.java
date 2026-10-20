package com.mavenapt.jobs;

/**
 * Every kind of background job. The lane decides which worker pool runs it
 * (and therefore how many run at once); maxAttempts bounds retries before the
 * job is marked DEAD.
 */
public enum JobType {
  /** Cut the chosen trailer clip from the private source video. */
  CUT_CLIP(JobLane.MEDIA, 3),
  /** Thumbnails across the whole film for the scene picker's timeline (one sprite). */
  TIMELINE_THUMBS(JobLane.MEDIA, 3),
  /** Extract a range of the source film as frames numbered by source frame index. */
  EXTRACT_FRAMES(JobLane.MEDIA, 3),
  /** Encode the source film into the encrypted HLS ladder that holders stream. */
  TRANSCODE(JobLane.TRANSCODE, 3),
  /**
   * Admin approval of a drop: metadata, contract (first drop only), cleanup, publish.
   * Chain lane, so blockchain transactions from the platform wallet never overlap.
   */
  PUBLISH_VIDEO(JobLane.CHAIN, 5),
  /**
   * Verify a lazy-mint purchase from its tx hash (retries while pending).
   * Read-only, so it runs in the housekeeping lane, not behind publishing.
   */
  CONFIRM_REDEEM(JobLane.HOUSEKEEPING, 8),
  /** Reconcile frames whose voucher expired without a confirmed purchase. */
  SYNC_LAZY_MINTS(JobLane.HOUSEKEEPING, 1),
  /** Delete storage objects nothing references any more (replaced trailers, frames). */
  DELETE_STORAGE(JobLane.HOUSEKEEPING, 5),
  /** Delete playback sessions past their retention (they are the access log). */
  PURGE_PLAYBACK_SESSIONS(JobLane.HOUSEKEEPING, 1),
  /** Close upload sessions whose 7-day window has passed. */
  EXPIRE_UPLOADS(JobLane.HOUSEKEEPING, 1),
  /** Discard drafts whose source upload never finished and went quiet (tab closed, browser gone). */
  DISCARD_ABANDONED_DRAFTS(JobLane.HOUSEKEEPING, 1);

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
