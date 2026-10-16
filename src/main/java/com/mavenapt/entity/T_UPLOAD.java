package com.mavenapt.entity;

import com.mavenapt.dto.UploadKind;
import com.mavenapt.dto.UploadStatus;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One browser-direct multipart upload into object storage. The row is the
 * server's record of what the client is allowed to upload; object storage
 * (ListParts) is the source of truth for which parts have arrived.
 */
@Data
@NoArgsConstructor
@Entity
@Table(
  name = "t_upload",
  indexes = {
    @Index(name = "idx_upload_video_kind", columnList = "videoId, kind"),
    @Index(name = "idx_upload_user_status", columnList = "userId, status"),
  }
)
public class T_UPLOAD {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Version
  private Long version;

  @Column(nullable = false)
  private Long videoId;

  @Column(nullable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private UploadKind kind;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private UploadStatus status;

  @Column(nullable = false, length = 512)
  private String objectKey;

  /** Multipart upload id issued by the storage provider. */
  @Column(nullable = false, length = 1024)
  private String storageUploadId;

  @Column(length = 512)
  private String fileName;

  @Column(length = 100)
  private String contentType;

  @Column(nullable = false)
  private Long size;

  @Column(nullable = false)
  private Long partSize;

  @Column(nullable = false)
  private Integer partCount;

  @Column(length = 1000)
  private String failureReason;

  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;
  private LocalDateTime completedAt;
  private LocalDateTime expiresAt;
}
