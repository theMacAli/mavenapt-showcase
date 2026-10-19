package com.mavenapt.repository;

import com.mavenapt.dto.UploadKind;
import com.mavenapt.dto.UploadStatus;
import com.mavenapt.entity.T_UPLOAD;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface UploadRepository extends JpaRepository<T_UPLOAD, Long> {
  List<T_UPLOAD> findByVideoIdAndKindAndStatus(
    Long videoId,
    UploadKind kind,
    UploadStatus status
  );

  List<T_UPLOAD> findByVideoIdAndStatusOrderByCreatedAtDesc(
    Long videoId,
    UploadStatus status
  );

  long countByUserIdAndStatus(Long userId, UploadStatus status);

  List<T_UPLOAD> findTop200ByStatusAndExpiresAtBefore(
    UploadStatus status,
    LocalDateTime before
  );

  /** Whether an upload of the video was started or signed parts after the given time. */
  boolean existsByVideoIdAndStatusAndUpdatedAtAfter(
    Long videoId,
    UploadStatus status,
    LocalDateTime after
  );

  /**
   * Marks a discarded draft's open uploads ABORTED. A bulk update (no version
   * check), so it can't conflict with the browser aborting the same session.
   */
  @Modifying
  @Transactional
  @Query(
    "UPDATE T_UPLOAD u SET u.status = com.mavenapt.dto.UploadStatus.ABORTED, u.failureReason = :reason, u.updatedAt = :now " +
    "WHERE u.videoId = :videoId AND u.status = com.mavenapt.dto.UploadStatus.INITIATED"
  )
  int abortOpen(@Param("videoId") Long videoId, @Param("reason") String reason, @Param("now") LocalDateTime now);

  @Modifying
  @Transactional
  @Query("UPDATE T_UPLOAD u SET u.updatedAt = :now WHERE u.id = :id")
  void touch(@Param("id") Long id, @Param("now") LocalDateTime now);
}
