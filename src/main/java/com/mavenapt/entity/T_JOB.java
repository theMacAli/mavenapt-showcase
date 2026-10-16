package com.mavenapt.entity;

import com.mavenapt.jobs.JobLane;
import com.mavenapt.jobs.JobStatus;
import com.mavenapt.jobs.JobType;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A durable background job. Workers claim rows with
 * {@code FOR UPDATE SKIP LOCKED} and hold a lease (locked_until) that they
 * renew while running; if a worker dies, the lease expires and another worker
 * picks the job up again. See {@link com.mavenapt.jobs.JobStore}.
 *
 * <p>Timestamps are {@link Instant} (timestamptz) because the claim query
 * compares them with the database's now().
 */
@Data
@NoArgsConstructor
@Entity
@Table(
  name = "t_job",
  indexes = {
    @Index(name = "idx_job_claim", columnList = "lane, status, runAt"),
    @Index(name = "idx_job_video", columnList = "videoId"),
    @Index(name = "idx_job_dedupe", columnList = "dedupeKey"),
  }
)
public class T_JOB {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 40)
  private JobType type;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private JobLane lane;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private JobStatus status;

  /** JSON-serialized payload record for the job's handler. */
  @Column(columnDefinition = "text")
  private String payload;

  /** The video this job works on, if any (for status pages and cleanup). */
  private Long videoId;

  /**
   * Identifies "the same piece of work": enqueueing with a key that already
   * has an active job returns that job instead of adding a duplicate.
   */
  @Column(length = 200)
  private String dedupeKey;

  @Column(nullable = false)
  private int attempts;

  @Column(nullable = false)
  private int maxAttempts;

  @Column(nullable = false)
  private int priority;

  @Column(nullable = false)
  private Instant runAt;

  @Column(length = 100)
  private String lockedBy;

  private Instant lockedUntil;

  @Column(columnDefinition = "text")
  private String lastError;

  @Column(nullable = false)
  private Instant createdAt;

  private Instant updatedAt;
  private Instant startedAt;
  private Instant finishedAt;
}
