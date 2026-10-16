package com.mavenapt.jobs;

import java.nio.file.Path;

/**
 * Per-attempt information for a handler.
 *
 * @param workDir scratch directory owned by this attempt; deleted afterwards
 */
public record JobContext(
  long jobId,
  JobType type,
  Long videoId,
  int attempt,
  int maxAttempts,
  Path workDir
) {
  public boolean isLastAttempt() {
    return attempt >= maxAttempts;
  }
}
