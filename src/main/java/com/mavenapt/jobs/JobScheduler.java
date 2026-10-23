package com.mavenapt.jobs;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Enqueues recurring housekeeping. The dedupe key means that with several
 * workers running, each run is still queued (and executed) only once.
 */
@Component
@ConditionalOnProperty(name = "jobs.worker.enabled", havingValue = "true", matchIfMissing = true)
public class JobScheduler {
  @Autowired
  private JobQueue jobQueue;

  @Scheduled(cron = "${jobs.schedule.expireUploads:0 7 * * * *}")
  void expireUploads() {
    jobQueue.enqueue(JobType.EXPIRE_UPLOADS, null, null, "housekeeping:expire-uploads");
  }

  @Scheduled(cron = "${jobs.schedule.discardAbandonedDrafts:0 */10 * * * *}")
  void discardAbandonedDrafts() {
    jobQueue.enqueue(JobType.DISCARD_ABANDONED_DRAFTS, null, null, "housekeeping:discard-abandoned-drafts");
  }

  @Scheduled(cron = "${jobs.schedule.purgePlaybackSessions:0 23 4 * * *}")
  void purgePlaybackSessions() {
    jobQueue.enqueue(JobType.PURGE_PLAYBACK_SESSIONS, null, null, "housekeeping:purge-playback-sessions");
  }

  @Scheduled(cron = "${jobs.schedule.syncLazyMints:0 */5 * * * *}")
  void syncLazyMints() {
    jobQueue.enqueue(JobType.SYNC_LAZY_MINTS, null, null, "housekeeping:sync-lazy-mints");
  }
}
