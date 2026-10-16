package com.mavenapt.dto;

public enum UploadStatus {
  /** Created; the client is uploading parts. */
  INITIATED,
  /** Parts assembled and the file passed verification. */
  COMPLETED,
  /** Cancelled by the user or replaced by a newer upload. */
  ABORTED,
  /** Assembled but rejected (wrong size, not a video, too long...). */
  FAILED,
}
