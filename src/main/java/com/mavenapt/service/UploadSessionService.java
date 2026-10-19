package com.mavenapt.service;

import com.mavenapt.dto.UploadKind;
import com.mavenapt.dto.UploadSessionDtos.StartUploadRequest;
import com.mavenapt.dto.UploadStatus;
import com.mavenapt.dto.VideoStatus;
import com.mavenapt.entity.T_UPLOAD;
import com.mavenapt.entity.T_VIDEO;
import com.mavenapt.exception.ConflictException;
import com.mavenapt.exception.ForbiddenException;
import com.mavenapt.exception.InvalidRequestException;
import com.mavenapt.exception.MediaProcessingException;
import com.mavenapt.exception.ResourceNotFoundException;
import com.mavenapt.jobs.MediaPipeline;
import com.mavenapt.repository.UploadRepository;
import com.mavenapt.repository.VideoRepository;
import com.mavenapt.service.MediaProbeService.VideoProbe;
import com.mavenapt.storage.ObjectStorage;
import com.mavenapt.storage.ObjectStorage.ObjectInfo;
import com.mavenapt.storage.ObjectStorage.UploadedPart;
import com.mavenapt.storage.StorageArea;
import com.mavenapt.storage.StorageKeys;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Browser-direct, resumable uploads. The browser uploads parts straight to
 * object storage with signed URLs; this service decides what may be uploaded,
 * signs parts, and verifies the assembled file before attaching it to the
 * video.
 */
@Service
public class UploadSessionService {
  private static final Logger log = LoggerFactory.getLogger(
    UploadSessionService.class
  );

  private static final long MIN_PART_SIZE = 5L * 1024 * 1024;
  private static final long MAX_PART_SIZE = 5L * 1024 * 1024 * 1024;
  private static final int MAX_PARTS = 10_000;
  private static final int MAX_PARTS_PER_SIGN_REQUEST = 100;
  private static final Duration PART_URL_TTL = Duration.ofHours(1);
  private static final Duration PROBE_URL_TTL = Duration.ofMinutes(15);
  private static final Duration SESSION_TTL = Duration.ofDays(7);
  private static final double MAX_TRAILER_SECONDS = 30.5; // 30s plus container rounding

  private static final Set<String> POSTER_TYPES = Set.of(
    "image/jpeg",
    "image/png",
    "image/webp"
  );

  @Value("${upload.maxSourceBytes:10737418240}") // 10 GiB
  private long maxSourceBytes;

  @Value("${upload.maxTrailerBytes:524288000}") // 500 MiB
  private long maxTrailerBytes;

  @Value("${upload.maxPosterBytes:10485760}") // 10 MiB
  private long maxPosterBytes;

  @Value("${upload.maxActivePerUser:3}")
  private int maxActivePerUser;

  @Autowired
  private UploadRepository uploadRepository;

  @Autowired
  private VideoRepository videoRepository;

  @Autowired
  private VideoOwnershipService videoOwnershipService;

  @Autowired
  private ObjectStorage storage;

  @Autowired
  private MediaProbeService mediaProbeService;

  @Autowired
  private MediaPipeline mediaPipeline;

  /** Creates an empty video so details/poster/credits can be filled while the source uploads. */
  public T_VIDEO createDraft(Long userId) {
    T_VIDEO video = new T_VIDEO();
    video.setUploaderId(userId);
    // The film's NFT metadata folder for its whole lifetime (see T_VIDEO.mediaFolder).
    video.setMediaFolder(java.util.UUID.randomUUID().toString());
    video.setUpload_date_time(LocalDateTime.now());
    video.setUpdated_at(LocalDateTime.now());
    video.setUpdated_by("Draft created");
    return videoRepository.save(video);
  }

  public T_UPLOAD start(Long userId, StartUploadRequest request) {
    if (request == null || request.kind() == null) {
      throw new InvalidRequestException("kind is required");
    }
    T_VIDEO video = videoOwnershipService.requireOwnedVideo(request.videoId(), userId);
    UploadService.requireEditable(video);
    // One draft is one film: its source can be retried or the draft deleted, never replaced.
    if (request.kind() == UploadKind.SOURCE && video.getUrl() != null) {
      throw new ConflictException("This draft's video is already uploaded");
    }

    long size = request.size() != null ? request.size() : 0;
    long partSize = request.partSize() != null ? request.partSize() : 0;
    String contentType = normalizeContentType(
      request.contentType(),
      request.fileName()
    );
    validateFile(request.kind(), size, contentType);
    validatePartSize(size, partSize);

    // Resume: the same file for the same slot reuses the open upload.
    for (T_UPLOAD existing : uploadRepository.findByVideoIdAndKindAndStatus(
      request.videoId(),
      request.kind(),
      UploadStatus.INITIATED
    )) {
      if (
        !isExpired(existing) &&
        existing.getSize() == size &&
        existing.getPartSize() == partSize &&
        Objects.equals(existing.getFileName(), request.fileName())
      ) {
        return existing;
      }
      abortQuietly(existing, "Replaced by a new upload");
    }

    if (
      uploadRepository.countByUserIdAndStatus(userId, UploadStatus.INITIATED) >=
      maxActivePerUser
    ) {
      throw new InvalidRequestException(
        "Too many uploads in progress; finish or cancel one first"
      );
    }

    String key = StorageKeys.newObject(areaFor(request.kind()), request.fileName());
    String storageUploadId = storage.createMultipartUpload(key, contentType);

    LocalDateTime now = LocalDateTime.now();
    T_UPLOAD upload = new T_UPLOAD();
    upload.setVideoId(request.videoId());
    upload.setUserId(userId);
    upload.setKind(request.kind());
    upload.setStatus(UploadStatus.INITIATED);
    upload.setObjectKey(key);
    upload.setStorageUploadId(storageUploadId);
    upload.setFileName(truncate(request.fileName(), 512));
    upload.setContentType(contentType);
    upload.setSize(size);
    upload.setPartSize(partSize);
    upload.setPartCount(partCount(size, partSize));
    upload.setCreatedAt(now);
    upload.setUpdatedAt(now);
    upload.setExpiresAt(now.plus(SESSION_TTL));
    upload = uploadRepository.save(upload);

    log.info(
      "Started {} upload {} for video {} ({} bytes, {} parts)",
      upload.getKind(),
      upload.getId(),
      upload.getVideoId(),
      size,
      upload.getPartCount()
    );
    return upload;
  }

  public T_UPLOAD get(Long userId, Long uploadId) {
    return requireOwned(userId, uploadId);
  }

  public List<T_UPLOAD> listActive(Long userId, Long videoId) {
    videoOwnershipService.requireOwnedVideo(videoId, userId);
    return uploadRepository
      .findByVideoIdAndStatusOrderByCreatedAtDesc(videoId, UploadStatus.INITIATED)
      .stream()
      .filter(upload -> !isExpired(upload))
      .toList();
  }

  public Map<Integer, String> signParts(
    Long userId,
    Long uploadId,
    List<Integer> partNumbers
  ) {
    T_UPLOAD upload = requireActive(userId, uploadId);
    // Activity marker: unfinished drafts with no recent activity are cleaned up.
    uploadRepository.touch(upload.getId(), LocalDateTime.now());
    if (partNumbers == null || partNumbers.isEmpty()) {
      throw new InvalidRequestException("partNumbers is required");
    }
    if (partNumbers.size() > MAX_PARTS_PER_SIGN_REQUEST) {
      throw new InvalidRequestException(
        "At most " + MAX_PARTS_PER_SIGN_REQUEST + " parts per request"
      );
    }

    Map<Integer, String> urls = new LinkedHashMap<>();
    for (Integer partNumber : partNumbers) {
      if (partNumber == null || partNumber < 1 || partNumber > upload.getPartCount()) {
        throw new InvalidRequestException(
          "Part number must be between 1 and " + upload.getPartCount()
        );
      }
      urls.put(
        partNumber,
        storage.presignUploadPart(
          upload.getObjectKey(),
          upload.getStorageUploadId(),
          partNumber,
          PART_URL_TTL
        )
      );
    }
    return urls;
  }

  /** Parts that already reached storage; the client re-sends only the rest. */
  public List<UploadedPart> listParts(Long userId, Long uploadId) {
    T_UPLOAD upload = requireOwned(userId, uploadId);
    if (upload.getStatus() != UploadStatus.INITIATED) return List.of();
    return storage.listParts(upload.getObjectKey(), upload.getStorageUploadId());
  }

  public T_UPLOAD complete(Long userId, Long uploadId) {
    T_UPLOAD upload = requireOwned(userId, uploadId);
    if (upload.getStatus() == UploadStatus.COMPLETED) {
      return upload; // idempotent retry
    }
    if (upload.getStatus() != UploadStatus.INITIATED) {
      throw new InvalidRequestException(
        "Upload " + uploadId + " is " + upload.getStatus().name().toLowerCase()
      );
    }

    // Storage is the source of truth for which parts arrived. A mismatch here
    // leaves the upload open so the client can resume.
    List<UploadedPart> parts = storage.listParts(
      upload.getObjectKey(),
      upload.getStorageUploadId()
    );
    checkPartsComplete(upload, parts);

    storage.completeMultipartUpload(
      upload.getObjectKey(),
      upload.getStorageUploadId(),
      parts
    );

    try {
      ObjectInfo info = storage
        .head(upload.getObjectKey())
        .orElseThrow(
          () -> new MediaProcessingException("Assembled file is missing")
        );
      if (info.size() != upload.getSize()) {
        throw new InvalidRequestException(
          "Uploaded size " + info.size() + " does not match declared " + upload.getSize()
        );
      }
      verifyAndAttach(upload);
    } catch (RuntimeException e) {
      fail(upload, e.getMessage());
      throw e instanceof InvalidRequestException || e instanceof MediaProcessingException
        ? e
        : new MediaProcessingException("Upload verification failed", e);
    }

    upload.setStatus(UploadStatus.COMPLETED);
    upload.setCompletedAt(LocalDateTime.now());
    upload.setUpdatedAt(LocalDateTime.now());
    log.info("Completed {} upload {} for video {}", upload.getKind(), uploadId, upload.getVideoId());
    return uploadRepository.save(upload);
  }

  public void abort(Long userId, Long uploadId) {
    T_UPLOAD upload = requireOwned(userId, uploadId);
    if (upload.getStatus() == UploadStatus.INITIATED) {
      storage.abortMultipartUpload(upload.getObjectKey(), upload.getStorageUploadId());
      upload.setStatus(UploadStatus.ABORTED);
      upload.setUpdatedAt(LocalDateTime.now());
      uploadRepository.save(upload);
    }
  }

  // ---- verification ----

  private void verifyAndAttach(T_UPLOAD upload) {
    T_VIDEO video = videoOwnershipService.requireVideo(upload.getVideoId());
    String key = upload.getObjectKey();

    switch (upload.getKind()) {
      case SOURCE -> {
        VideoProbe probe = probeVideo(key);
        String previous = video.getUrl();
        String previousTimeline = video.getTimelineSprite();
        applySourceMetadata(video, upload, probe);
        video.setUrl(storage.reference(key));
        // The old timeline shows the old film; the new one is generated below.
        video.setTimelineSprite(null);
        video.setTimelineThumbs(null);
        video.setTimelineColumns(null);
        video.setTimelineTileWidth(null);
        video.setTimelineTileHeight(null);
        touch(video, "Source video uploaded");
        videoRepository.save(video);
        deleteReplacedObject(previous, key);
        deleteReplacedObject(previousTimeline, key);
        mediaPipeline.sourceUploaded(video);
      }
      case TRAILER -> {
        VideoProbe probe = probeVideo(key);
        if (probe.durationSeconds() > MAX_TRAILER_SECONDS) {
          throw new InvalidRequestException("Trailer must be 30 seconds or shorter");
        }
        // Preview only: frames come from a range of the source (POST /api/upload/frames).
        mediaPipeline.trailerUploaded(video, key, storage.reference(key));
      }
      case POSTER -> {
        String previous = video.getThumbnail();
        video.setThumbnail(storage.reference(key));
        touch(video, "Poster Upload");
        videoRepository.save(video);
        deleteReplacedObject(previous, key);
      }
    }
  }

  private VideoProbe probeVideo(String key) {
    VideoProbe probe = mediaProbeService.probeVideo(
      storage.presignGet(key, PROBE_URL_TTL)
    );
    if (probe.durationSeconds() <= 0 || probe.width() <= 0 || probe.height() <= 0) {
      throw new InvalidRequestException("File is not a playable video");
    }
    return probe;
  }

  private void applySourceMetadata(T_VIDEO video, T_UPLOAD upload, VideoProbe probe) {
    video.setDuration(Duration.ofMillis(Math.round(probe.durationSeconds() * 1000)));
    video.setWidth(probe.width());
    video.setHeight(probe.height());
    video.setResolution(probe.width() + "x" + probe.height());
    video.setAspect_ratio(String.format("%.2f", (double) probe.width() / probe.height()));
    video.setCodec(probe.codec());
    video.setFrame_rate(probe.frameRate());
    video.setFrameRateFraction(probe.frameRateFraction());
    video.setBitrate(probe.bitrate());
    video.setFormatBitrate(probe.formatBitrate());
    video.setEncoder(probe.encoder());
    video.setSize(String.valueOf(upload.getSize()));
    String ext = StorageKeys.extension(upload.getFileName());
    video.setFormat(ext.isEmpty() ? null : ext.substring(1));
  }

  /** Removes the file a new upload replaced, if it lives in our storage. */
  private void deleteReplacedObject(String previousReference, String newKey) {
    if (previousReference == null) return;
    try {
      String previousKey = storage.keyFromReference(previousReference);
      if (!previousKey.equals(newKey)) storage.deleteAll(List.of(previousKey));
    } catch (RuntimeException e) {
      // Legacy S3 object or already gone; nothing to clean up here.
      log.debug("Not deleting replaced object {}: {}", previousReference, e.getMessage());
    }
  }

  // ---- validation ----

  private void validateFile(UploadKind kind, long size, String contentType) {
    if (size <= 0) throw new InvalidRequestException("size must be positive");

    long max = switch (kind) {
      case SOURCE -> maxSourceBytes;
      case TRAILER -> maxTrailerBytes;
      case POSTER -> maxPosterBytes;
    };
    if (size > max) {
      throw new InvalidRequestException(
        kind.name().toLowerCase() + " exceeds the " + (max / (1024 * 1024)) + " MB limit"
      );
    }

    boolean allowed = kind == UploadKind.POSTER
      ? POSTER_TYPES.contains(contentType)
      : contentType.startsWith("video/");
    if (!allowed) {
      throw new InvalidRequestException(
        "Unsupported file type for " + kind.name().toLowerCase() + ": " + contentType
      );
    }
  }

  private void validatePartSize(long size, long partSize) {
    if (partSize < MIN_PART_SIZE || partSize > MAX_PART_SIZE) {
      throw new InvalidRequestException("partSize must be between 5 MiB and 5 GiB");
    }
    if (partCount(size, partSize) > MAX_PARTS) {
      throw new InvalidRequestException(
        "partSize too small: more than " + MAX_PARTS + " parts"
      );
    }
  }

  private void checkPartsComplete(T_UPLOAD upload, List<UploadedPart> parts) {
    int expected = upload.getPartCount();
    if (parts.size() != expected) {
      throw new InvalidRequestException(
        "Upload incomplete: " + parts.size() + " of " + expected + " parts received"
      );
    }
    long total = 0;
    for (int i = 0; i < parts.size(); i++) {
      UploadedPart part = parts.get(i);
      if (part.partNumber() != i + 1) {
        throw new InvalidRequestException("Upload is missing part " + (i + 1));
      }
      boolean last = i == parts.size() - 1;
      // R2 requires every part except the last to have the same size.
      if (!last && part.size() != upload.getPartSize()) {
        throw new InvalidRequestException(
          "Part " + part.partNumber() + " has the wrong size; re-upload it"
        );
      }
      total += part.size();
    }
    if (total != upload.getSize()) {
      throw new InvalidRequestException(
        "Received " + total + " bytes but the file is " + upload.getSize()
      );
    }
  }

  // ---- helpers ----

  private T_UPLOAD requireOwned(Long userId, Long uploadId) {
    T_UPLOAD upload = uploadRepository
      .findById(uploadId)
      .orElseThrow(() -> new ResourceNotFoundException("Upload not found: " + uploadId));
    if (!Objects.equals(upload.getUserId(), userId)) {
      throw new ForbiddenException("You do not own upload " + uploadId);
    }
    return upload;
  }

  private T_UPLOAD requireActive(Long userId, Long uploadId) {
    T_UPLOAD upload = requireOwned(userId, uploadId);
    if (upload.getStatus() != UploadStatus.INITIATED) {
      throw new InvalidRequestException(
        "Upload " + uploadId + " is " + upload.getStatus().name().toLowerCase()
      );
    }
    if (isExpired(upload)) {
      throw new InvalidRequestException("Upload " + uploadId + " has expired; start again");
    }
    return upload;
  }

  private void fail(T_UPLOAD upload, String reason) {
    try {
      storage.deleteAll(List.of(upload.getObjectKey()));
    } catch (RuntimeException e) {
      log.warn("Could not delete rejected upload {}", upload.getObjectKey(), e);
    }
    upload.setStatus(UploadStatus.FAILED);
    upload.setFailureReason(truncate(reason, 1000));
    upload.setUpdatedAt(LocalDateTime.now());
    uploadRepository.save(upload);
    log.warn("Rejected {} upload {}: {}", upload.getKind(), upload.getId(), reason);
  }

  private void abortQuietly(T_UPLOAD upload, String reason) {
    try {
      storage.abortMultipartUpload(upload.getObjectKey(), upload.getStorageUploadId());
    } catch (RuntimeException e) {
      log.warn("Could not abort upload {}", upload.getId(), e);
    }
    upload.setStatus(UploadStatus.ABORTED);
    upload.setFailureReason(reason);
    upload.setUpdatedAt(LocalDateTime.now());
    uploadRepository.save(upload);
  }

  private static StorageArea areaFor(UploadKind kind) {
    return switch (kind) {
      case SOURCE -> StorageArea.VIDEOS;
      case TRAILER -> StorageArea.TRAILERS;
      case POSTER -> StorageArea.POSTERS;
    };
  }

  private static String normalizeContentType(String contentType, String fileName) {
    String type = contentType == null ? "" : contentType.trim().toLowerCase();
    int semicolon = type.indexOf(';');
    if (semicolon >= 0) type = type.substring(0, semicolon).trim();
    if (type.isEmpty() || type.equals("application/octet-stream")) {
      type = StorageKeys.contentType(fileName);
    }
    if (type.length() > 100) {
      throw new InvalidRequestException("contentType is too long");
    }
    return type;
  }

  private static int partCount(long size, long partSize) {
    return (int) ((size + partSize - 1) / partSize);
  }

  private static boolean isExpired(T_UPLOAD upload) {
    return upload.getExpiresAt() != null && upload.getExpiresAt().isBefore(LocalDateTime.now());
  }

  private static void touch(T_VIDEO video, String updatedBy) {
    video.setUpdated_at(LocalDateTime.now());
    video.setUpdated_by(updatedBy);
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }
}
