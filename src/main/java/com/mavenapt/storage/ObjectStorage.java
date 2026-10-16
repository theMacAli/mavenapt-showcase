package com.mavenapt.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Provider-neutral object storage (Cloudflare R2, AWS S3, MinIO...) split
 * into a public and a private bucket; the bucket is chosen from the key's
 * {@link StorageArea}.
 *
 * <p>Write methods return a <em>reference</em> to persist: the public URL for
 * public areas, or the bare key (e.g. {@code videos/uuid.mp4}) for private
 * ones. Use {@link #readableUrl} to turn any reference into something a
 * client can load.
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
}
