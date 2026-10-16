package com.mavenapt.storage;

import com.mavenapt.exception.MediaProcessingException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@Service
public class S3CompatibleObjectStorage implements ObjectStorage {
  private static final Logger log = LoggerFactory.getLogger(
    S3CompatibleObjectStorage.class
  );
  private static final int MAX_KEYS_PER_DELETE = 1000;

  @Autowired
  private S3Client s3Client;

  @Value("${storage.bucket}")
  private String bucket;

  /** Public origin serving the bucket, e.g. https://media.mavenapt.com */
  @Value("${storage.publicBaseUrl}")
  private String publicBaseUrl;

  @Override
  public String putFile(String key, Path file, String contentType) {
    s3Client.putObject(putRequest(key, contentType), RequestBody.fromFile(file));
    return publicUrl(key);
  }

  @Override
  public String putStream(
    String key,
    InputStream in,
    long contentLength,
    String contentType
  ) {
    s3Client.putObject(
      putRequest(key, contentType),
      RequestBody.fromInputStream(in, contentLength)
    );
    return publicUrl(key);
  }

  @Override
  public void downloadTo(String key, Path target) {
    GetObjectRequest request = GetObjectRequest
      .builder()
      .bucket(bucket)
      .key(key)
      .build();
    try (
      ResponseInputStream<GetObjectResponse> in = s3Client.getObject(request)
    ) {
      Files.createDirectories(target.getParent());
      Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw new MediaProcessingException("Failed to download " + key, e);
    }
  }

  @Override
  public void deleteAll(List<String> keys) {
    if (keys == null || keys.isEmpty()) return;

    for (int i = 0; i < keys.size(); i += MAX_KEYS_PER_DELETE) {
      List<ObjectIdentifier> batch = new ArrayList<>();
      for (String key : keys.subList(
        i,
        Math.min(i + MAX_KEYS_PER_DELETE, keys.size())
      )) {
        batch.add(ObjectIdentifier.builder().key(key).build());
      }

      DeleteObjectsResponse response = s3Client.deleteObjects(
        DeleteObjectsRequest
          .builder()
          .bucket(bucket)
          .delete(Delete.builder().objects(batch).quiet(true).build())
          .build()
      );
      if (response.hasErrors() && !response.errors().isEmpty()) {
        log.warn(
          "Failed to delete {} of {} objects, first error: {}",
          response.errors().size(),
          batch.size(),
          response.errors().get(0)
        );
      }
    }
  }

  @Override
  public String publicUrl(String key) {
    return baseUrl() + "/" + key;
  }

  @Override
  public String keyFromUrl(String url) {
    String prefix = baseUrl() + "/";
    if (url == null || !url.startsWith(prefix)) {
      throw new MediaProcessingException(
        "Object is not in the configured storage (" +
        url +
        "); migrate it to R2 first"
      );
    }
    return url.substring(prefix.length());
  }

  private PutObjectRequest putRequest(String key, String contentType) {
    return PutObjectRequest
      .builder()
      .bucket(bucket)
      .key(key)
      .contentType(contentType)
      .build();
  }

  private String baseUrl() {
    return publicBaseUrl.endsWith("/")
      ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1)
      : publicBaseUrl;
  }
}
