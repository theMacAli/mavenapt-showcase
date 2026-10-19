package com.mavenapt.repository;

import com.mavenapt.entity.T_JOB;
import com.mavenapt.jobs.JobLane;
import com.mavenapt.jobs.JobStatus;
import com.mavenapt.jobs.JobType;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface JobRepository extends JpaRepository<T_JOB, Long> {
  List<T_JOB> findByDedupeKeyAndStatusIn(
    String dedupeKey,
    Collection<JobStatus> statuses
  );

  boolean existsByDedupeKeyAndStatusIn(String dedupeKey, Collection<JobStatus> statuses);

  List<T_JOB> findByVideoIdOrderByIdDesc(Long videoId);

  List<T_JOB> findByOrderByIdDesc(Pageable pageable);

  List<T_JOB> findByStatusOrderByIdDesc(JobStatus status, Pageable pageable);

  List<T_JOB> findByTypeOrderByIdDesc(JobType type, Pageable pageable);

  long countByLaneAndStatusIn(JobLane lane, Collection<JobStatus> statuses);
}
