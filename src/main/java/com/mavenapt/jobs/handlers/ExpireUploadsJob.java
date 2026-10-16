package com.mavenapt.jobs.handlers;

import com.mavenapt.dto.UploadStatus;
import com.mavenapt.entity.T_UPLOAD;
import com.mavenapt.jobs.JobContext;
import com.mavenapt.jobs.JobHandler;
import com.mavenapt.jobs.JobType;
import com.mavenapt.repository.UploadRepository;
import com.mavenapt.storage.ObjectStorage;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Closes upload sessions that were never completed within their 7-day window:
 * aborts the multipart upload in storage (freeing its parts) and marks the
 * row ABORTED. Scheduled hourly by {@link com.mavenapt.jobs.JobScheduler}.
 */
@Component
public class ExpireUploadsJob implements JobHandler<Void> {
  private static final Logger log = LoggerFactory.getLogger(ExpireUploadsJob.class);

  @Autowired
  private UploadRepository uploadRepository;

  @Autowired
  private ObjectStorage storage;

  @Override
  public JobType type() {
    return JobType.EXPIRE_UPLOADS;
  }

  @Override
  public Class<Void> payloadType() {
    return Void.class;
  }

  @Override
  public void handle(Void payload, JobContext context) {
    int expired = 0;
    List<T_UPLOAD> batch;
    do {
      batch =
        uploadRepository.findTop200ByStatusAndExpiresAtBefore(
          UploadStatus.INITIATED,
          LocalDateTime.now()
        );
      for (T_UPLOAD upload : batch) {
        try {
          storage.abortMultipartUpload(upload.getObjectKey(), upload.getStorageUploadId());
        } catch (RuntimeException e) {
          log.warn("Could not abort expired upload {} in storage", upload.getId(), e);
        }
        upload.setStatus(UploadStatus.ABORTED);
        upload.setFailureReason("Expired before completion");
        upload.setUpdatedAt(LocalDateTime.now());
        uploadRepository.save(upload);
        expired++;
      }
    } while (batch.size() == 200 && !Thread.currentThread().isInterrupted());

    if (expired > 0) log.info("Expired {} unfinished upload(s)", expired);
  }
}
