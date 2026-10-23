package com.mavenapt.jobs;

/**
 * Worker pools. Each lane has its own concurrency limit (jobs.lanes.*), so
 * CPU-heavy ffmpeg work cannot crowd out quick housekeeping, and blockchain
 * transactions from one wallet never run concurrently.
 */
public enum JobLane {
  MEDIA,
  /** Encoding whole films (long, CPU-heavy, run at low priority). */
  TRANSCODE,
  CHAIN,
  HOUSEKEEPING,
}
