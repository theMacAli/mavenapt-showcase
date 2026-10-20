package com.mavenapt.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Provider-neutral object storage (Cloudflare R2, AWS S3, MinIO...) split
 * into a public and a private bucket; the bucket is chosen from the key's
 * {@link StorageArea}.
 *
 * <p>Write methods return a <em>reference</em> to persist: the bare key (e.g.
 * {@code posters/uuid.jpg} or {@code videos/uuid.mp4}). Public references are
 * turned into URLs when sent to clients ({@link PublicMediaUrls}); private ones
 * become signed URLs through {@link #readableUrl}.
 */
public interface ObjectStorage {
  String putFile(String key, Path file, String contentType);

  String putStream(
    String key,
    InputStream in,
    long contentLength,
    String contentType
  );

  void downloadTo(String key, Path target);

  void deleteAll(List<String> keys);

  /**
   * Deletes every object under a folder such as {@code frames/<folder>/}.
   * Refuses prefixes shallower than area/folder/ so a bug cannot wipe a whole
   * area. Returns the number of objects deleted.
   */
  int deletePrefix(String prefix);

  /** What to persist for a key (the key itself; see the class comment). */
  String reference(String key);

  /** Public URL of an object in a public area. */
  String publicUrl(String key);

  /** Short-lived GET URL for any object, public or private. */
  String presignGet(String key, Duration ttl);

  /** Key behind a stored reference; fails for references from elsewhere. */
  String keyFromReference(String reference);

  /**
   * URL a client can load for a stored reference: public URLs as-is, private
   * keys as signed URLs valid for {@code ttl}. Legacy absolute URLs that were
   * not migrated are returned unchanged.
   */
  String readableUrl(String reference, Duration ttl);

  /** Size and type of a stored object, or empty if it does not exist. */
  Optional<ObjectInfo> head(String key);

  // ---- Multipart uploads (browser uploads parts directly via signed URLs) ----

  /** Starts a multipart upload and returns the storage upload id. */
  String createMultipartUpload(String key, String contentType);

  String presignUploadPart(
    String key,
    String uploadId,
    int partNumber,
    Duration ttl
  );

  /** Parts already stored, ordered by part number. */
  List<UploadedPart> listParts(String key, String uploadId);

  void completeMultipartUpload(
    String key,
    String uploadId,
    List<UploadedPart> parts
  );

  void abortMultipartUpload(String key, String uploadId);

  record ObjectInfo(long size, String contentType) {}

  record UploadedPart(int partNumber, String eTag, long size) {}
}
