package com.mavenapt.repository;

import com.mavenapt.dto.UploadKind;
import com.mavenapt.dto.UploadStatus;
import com.mavenapt.entity.T_UPLOAD;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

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
}
