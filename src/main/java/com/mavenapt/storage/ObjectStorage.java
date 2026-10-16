package com.mavenapt.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Provider-neutral object storage (Cloudflare R2, AWS S3, MinIO...).
 * Write methods return the object's public URL.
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

  String publicUrl(String key);

  /** Inverse of publicUrl; fails for URLs this storage did not issue. */
  String keyFromUrl(String url);
}
