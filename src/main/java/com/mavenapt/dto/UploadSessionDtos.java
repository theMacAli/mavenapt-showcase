package com.mavenapt.dto;

import com.mavenapt.entity.T_UPLOAD;
import java.util.List;
import java.util.Map;

/** Request/response bodies for /api/upload/sessions. */
public final class UploadSessionDtos {

  private UploadSessionDtos() {}

  public record StartUploadRequest(
    Long videoId,
    UploadKind kind,
    String fileName,
    String contentType,
    Long size,
    /** Bytes per part chosen by the client; every part but the last must be exactly this size. */
    Long partSize
  ) {}

  public record SignPartsRequest(List<Integer> partNumbers) {}

  public record SignPartsResponse(Map<Integer, String> urls) {}

  public record DraftResponse(Long videoId) {}

  public record UploadedPartResponse(int partNumber, String eTag, long size) {}

  public record UploadSessionResponse(
    Long uploadId,
    Long videoId,
    UploadKind kind,
    UploadStatus status,
    String key,
    String fileName,
    long size,
    long partSize,
    int partCount,
    String failureReason
  ) {
    public static UploadSessionResponse of(T_UPLOAD upload) {
      return new UploadSessionResponse(
        upload.getId(),
        upload.getVideoId(),
        upload.getKind(),
        upload.getStatus(),
        upload.getObjectKey(),
        upload.getFileName(),
        upload.getSize(),
        upload.getPartSize(),
        upload.getPartCount(),
        upload.getFailureReason()
      );
    }
  }
}
