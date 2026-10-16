package com.mavenapt.jobs;

/**
 * Thrown by a handler when retrying cannot help (bad input, missing source).
 * The job goes straight to DEAD instead of using its remaining attempts.
 */
public class NonRetryableJobException extends RuntimeException {
  public NonRetryableJobException(String message) {
    super(message);
  }

  public NonRetryableJobException(String message, Throwable cause) {
    super(message, cause);
  }
}
