package com.mavenapt.storage;

import com.mavenapt.exception.MediaProcessingException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

@Service
public class S3CompatibleObjectStorage implements ObjectStorage {
  private static final Logger log = LoggerFactory.getLogger(
    S3CompatibleObjectStorage.class
  );
  private static final int MAX_KEYS_PER_DELETE = 1000;

  @Autowired
  private S3Client s3Client;

  @Autowired
  private S3Presigner s3Presigner;

  @Value("${storage.publicBucket}")
  private String publicBucket;

  @Value("${storage.privateBucket}")
  private String privateBucket;

  /** Origin serving the public bucket, e.g. https://media.mavenapt.com */
  @Value("${storage.publicBaseUrl}")
  private String publicBaseUrl;

  @Override
  public String putFile(String key, Path file, String contentType) {
    s3Client.putObject(putRequest(key, contentType), RequestBody.fromFile(file));
    return reference(key);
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
    return reference(key);
  }

  @Override
  public void downloadTo(String key, Path target) {
    GetObjectRequest request = GetObjectRequest
      .builder()
      .bucket(bucketFor(key))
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

    Map<String, List<String>> keysByBucket = keys
      .stream()
      .collect(Collectors.groupingBy(this::bucketFor));

    keysByBucket.forEach(
      (bucket, bucketKeys) -> {
        for (int i = 0; i < bucketKeys.size(); i += MAX_KEYS_PER_DELETE) {
          deleteBatch(
            bucket,
            bucketKeys.subList(
              i,
              Math.min(i + MAX_KEYS_PER_DELETE, bucketKeys.size())
            )
          );
        }
      }
    );
  }

  @Override
  public int deletePrefix(String prefix) {
    if (prefix == null || !prefix.matches("[a-z]+/[A-Za-z0-9._-]+/")) {
      throw new IllegalArgumentException("Refusing to delete prefix: " + prefix);
    }
    String bucket = bucketFor(prefix);
    int deleted = 0;
    String token = null;
    do {
      ListObjectsV2Response page = s3Client.listObjectsV2(
        ListObjectsV2Request
          .builder()
          .bucket(bucket)
          .prefix(prefix)
          .continuationToken(token)
          .build()
      );
      List<String> keys = page.contents().stream().map(S3Object::key).toList();
      if (!keys.isEmpty()) {
        deleteBatch(bucket, keys);
        deleted += keys.size();
      }
      token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
    } while (token != null);
    return deleted;
  }

  @Override
  public String publicUrl(String key) {
    if (!StorageArea.ofKey(key).isPublic()) {
      throw new IllegalArgumentException(
        "Private object has no public URL: " + key
      );
    }
    return baseUrl() + "/" + key;
  }

  @Override
  public String presignGet(String key, Duration ttl) {
    GetObjectPresignRequest request = GetObjectPresignRequest
      .builder()
      .signatureDuration(ttl)
      .getObjectRequest(
        GetObjectRequest.builder().bucket(bucketFor(key)).key(key).build()
      )
      .build();
    return s3Presigner.presignGetObject(request).url().toString();
  }

  @Override
  public String keyFromReference(String reference) {
    String prefix = baseUrl() + "/";
    if (reference != null && reference.startsWith(prefix)) {
      return reference.substring(prefix.length());
    }
    if (StorageArea.isKnownKey(reference)) {
      return reference;
    }
    throw new MediaProcessingException(
      "Object is not in the configured storage (" +
      reference +
      "); migrate it to R2 first"
    );
  }

  @Override
  public String readableUrl(String reference, Duration ttl) {
    if (reference == null || reference.isBlank()) return reference;
    if (StorageArea.isKnownKey(reference)) {
      return StorageArea.ofKey(reference).isPublic()
        ? publicUrl(reference)
        : presignGet(reference, ttl);
    }
    // Public R2 URL, or a legacy S3 URL that has not been migrated yet.
    return reference;
  }

  @Override
  public Optional<ObjectInfo> head(String key) {
    try {
      HeadObjectResponse response = s3Client.headObject(
        HeadObjectRequest.builder().bucket(bucketFor(key)).key(key).build()
      );
      return Optional.of(
        new ObjectInfo(response.contentLength(), response.contentType())
      );
    } catch (NoSuchKeyException e) {
      return Optional.empty();
    }
  }

  @Override
  public String createMultipartUpload(String key, String contentType) {
    return s3Client
      .createMultipartUpload(
        CreateMultipartUploadRequest
          .builder()
          .bucket(bucketFor(key))
          .key(key)
          .contentType(contentType)
          .cacheControl(StorageArea.ofKey(key).cacheControl())
          .build()
      )
      .uploadId();
  }

  @Override
  public String presignUploadPart(
    String key,
    String uploadId,
    int partNumber,
    Duration ttl
  ) {
    UploadPartPresignRequest request = UploadPartPresignRequest
      .builder()
      .signatureDuration(ttl)
      .uploadPartRequest(
        UploadPartRequest
          .builder()
          .bucket(bucketFor(key))
          .key(key)
          .uploadId(uploadId)
          .partNumber(partNumber)
          .build()
      )
      .build();
    return s3Presigner.presignUploadPart(request).url().toString();
  }

  @Override
  public List<UploadedPart> listParts(String key, String uploadId) {
    List<UploadedPart> parts = new ArrayList<>();
    Integer marker = null;
    while (true) {
      ListPartsResponse response = s3Client.listParts(
        ListPartsRequest
          .builder()
          .bucket(bucketFor(key))
          .key(key)
          .uploadId(uploadId)
          .partNumberMarker(marker)
          .build()
      );
      for (Part part : response.parts()) {
        parts.add(new UploadedPart(part.partNumber(), part.eTag(), part.size()));
      }
      if (!Boolean.TRUE.equals(response.isTruncated())) break;
      marker = response.nextPartNumberMarker();
    }
    parts.sort(Comparator.comparingInt(UploadedPart::partNumber));
    return parts;
  }

  @Override
  public void completeMultipartUpload(
    String key,
    String uploadId,
    List<UploadedPart> parts
  ) {
    List<CompletedPart> completed = parts
      .stream()
      .sorted(Comparator.comparingInt(UploadedPart::partNumber))
      .map(
        p -> CompletedPart.builder().partNumber(p.partNumber()).eTag(p.eTag()).build()
      )
      .collect(Collectors.toList());

    s3Client.completeMultipartUpload(
      CompleteMultipartUploadRequest
        .builder()
        .bucket(bucketFor(key))
        .key(key)
        .uploadId(uploadId)
        .multipartUpload(CompletedMultipartUpload.builder().parts(completed).build())
        .build()
    );
  }

  @Override
  public void abortMultipartUpload(String key, String uploadId) {
    try {
      s3Client.abortMultipartUpload(
        AbortMultipartUploadRequest
          .builder()
          .bucket(bucketFor(key))
          .key(key)
          .uploadId(uploadId)
          .build()
      );
    } catch (NoSuchUploadException e) {
      log.info("Multipart upload {} for {} was already gone", uploadId, key);
    }
  }

  @Override
  public String reference(String key) {
    // Bare keys for public objects too: URLs are built when serving
    // (PublicMediaUrls), so the media domain can change without a migration.
    StorageArea.ofKey(key);
    return key;
  }

  private String bucketFor(String key) {
    return StorageArea.ofKey(key).isPublic() ? publicBucket : privateBucket;
  }

  private void deleteBatch(String bucket, List<String> keys) {
    List<ObjectIdentifier> objects = new ArrayList<>();
    for (String key : keys) {
      objects.add(ObjectIdentifier.builder().key(key).build());
    }

    DeleteObjectsResponse response = s3Client.deleteObjects(
      DeleteObjectsRequest
        .builder()
        .bucket(bucket)
        .delete(Delete.builder().objects(objects).quiet(true).build())
        .build()
    );
    if (response.hasErrors() && !response.errors().isEmpty()) {
      log.warn(
        "Failed to delete {} of {} objects in {}, first error: {}",
        response.errors().size(),
        objects.size(),
        bucket,
        response.errors().get(0)
      );
    }
  }

  private PutObjectRequest putRequest(String key, String contentType) {
    return PutObjectRequest
      .builder()
      .bucket(bucketFor(key))
      .key(key)
      .contentType(contentType)
      .cacheControl(StorageArea.ofKey(key).cacheControl())
      .build();
  }

  private String baseUrl() {
    return publicBaseUrl.endsWith("/")
      ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1)
      : publicBaseUrl;
  }
}
