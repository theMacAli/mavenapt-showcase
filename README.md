# MavenApt showcase: direct resumable uploads and a durable job queue

This repository is an excerpt from **MavenApt**, a platform I'm building where independent filmmakers upload their films and sell individual frames as collectibles. The full product is private. This repo contains two of its core backend systems, with their real commit history:

1. **Browser-direct, resumable multipart uploads to Cloudflare R2.** Film files of up to 10 GiB go from the browser straight to object storage, never through the API server, and an interrupted upload resumes from the last stored part.
2. **A Postgres-backed job queue** for slow or failure-prone work, with leases, heartbeats, retries with backoff, and safe recovery when a worker dies.

Stack: Java 17, Spring Boot 3.5, Spring Data JPA, PostgreSQL, AWS SDK v2 (S3 API against R2), and on the frontend TypeScript, React and Uppy 5.

## Why direct uploads

The first version of MavenApt sent whole video files through the Spring Boot server to S3. Large files tied up server memory and threads, and a dropped connection meant starting the upload over. The current design keeps the API in control without touching file bytes:

```
Browser                          API (this repo)                         R2
   |  POST /api/upload/sessions  ->  validate size/type, create multipart  -> CreateMultipartUpload
   |  <- session {uploadId, partCount}
   |  POST /sessions/{id}/parts/sign -> presign up to 100 part URLs (1 h)
   |  PUT part bytes  ----------------------------------------------------------------> R2
   |  (connection drops, page reloads...)
   |  POST /sessions again (same file) -> returns the SAME open session
   |  GET  /sessions/{id}/parts      ->  list parts R2 already has         <- ListParts
   |  PUT only the missing parts  -------------------------------------------------------> R2
   |  POST /sessions/{id}/complete   ->  list parts from R2, check count, sizes and total,
   |                                     CompleteMultipartUpload, HEAD the result,
   |                                     ffprobe through a short-lived signed URL,
   |                                     attach to the video
```

Design points:

- **Storage is the source of truth.** On `complete`, the server lists parts from R2 itself instead of trusting ETags from the client, checks every part except the last matches the fixed part size (an R2 requirement), and checks the byte total. If parts are missing, it returns `400` and the session stays open, so the client resumes instead of starting over.
- **Idempotent and retry-safe.** Calling `complete` on a finished session returns it unchanged. Re-starting the same file for the same slot returns the open session.
- **Ownership comes from the authenticated user**, never from a `userId` in the request.
- **Verification before attaching.** A source film must probe as a playable video (ffprobe); a trailer must be 30 seconds or shorter. A rejected file is deleted and the session is marked `FAILED` with a reason.
- **Abandoned uploads are cleaned up.** Sessions expire after 7 days, and an hourly `EXPIRE_UPLOADS` job aborts them in R2 so unfinished parts don't keep costing storage.
- **Two buckets.** Full films go to a private bucket and are only read through signed URLs; posters and trailers go to a public bucket behind a CDN domain.

## The job queue

Trailer cuts, frame extraction, transcoding, publishing and housekeeping run as rows in a `t_job` table instead of in a separate queue service.

- **Claiming:** workers claim due jobs with `SELECT ... FOR UPDATE SKIP LOCKED`, so several workers can poll the same table without taking the same job.
- **Leases and heartbeats:** a running job holds a 2-minute lease that the worker renews about every 40 seconds. If the worker crashes, the lease expires and another worker picks the job up, so a restart never leaves a video stuck in "processing".
- **Fenced writes:** every state change after the claim checks `locked_by`, so a stalled worker that lost its lease can't overwrite the new owner's result.
- **Retries:** exponential backoff with ±20% jitter (30 s up to 30 min). `NonRetryableJobException` sends a job straight to `DEAD`, and the handler's `onDead` hook runs.
- **Lanes:** separate concurrency limits for CPU-heavy media work, transcoding, blockchain transactions (one at a time) and housekeeping.
- **Graceful shutdown:** a stopping worker hands its in-flight jobs back to the queue and refunds the attempt.


## Frontend

[`frontend/`](frontend/) holds the browser side of the upload flow from the Next.js app.

- [`sessionsApi.ts`](frontend/src/lib/upload/sessionsApi.ts) calls the session API and picks a part size that keeps a file under 10,000 parts.
- [`uploader.ts`](frontend/src/lib/upload/uploader.ts) wires Uppy's S3 multipart plugin to the backend: 4 parts in parallel, retries with increasing delays on network errors and 5xx responses but not on validation errors, and resume after a reload. Uppy normally aborts a multipart upload after any failed request; this code only deletes the server session when the user cancels, so a failed upload stays resumable.

## Code map

| Path | What it is |
| --- | --- |
| `controller/UploadSessionController` | REST endpoints for drafts and upload sessions |
| `service/UploadSessionService` | Validation, resume, part signing, completion checks, verification |
| `storage/ObjectStorage`, `S3CompatibleObjectStorage` | Storage interface and its S3-API implementation for R2 |
| `storage/StorageArea`, `StorageKeys` | Bucket/prefix layout and object key rules |
| `jobs/JobStore` | The SQL for claiming, heartbeats and fenced state changes |
| `jobs/JobWorker`, `JobQueue`, `JobScheduler` | Polling, lanes, retries, shutdown, enqueueing, recurring jobs |
| `jobs/handlers/ExpireUploadsJob` | Aborts expired upload sessions |
| `src/test/.../JobQueueCancelTest` | Unit test for cancelling a queued job |
| `frontend/src/lib/upload/` | Browser side: Uppy multipart uploader and the session API client |

This is a code sample to read, not a runnable project. Classes it uses from the rest of MavenApt (the video entity, authentication, media processing, exception handling, configuration) are left out, so it does not build on its own.

## History and AI use

The commits in this repo are the real history of these files from MavenApt's private repositories, filtered down to the files included here; commits that touched only other parts of the product were dropped.

I use AI coding tools in my work. Commits with a `Co-Authored-By: Claude` trailer were written with Claude Code: I set the design and requirements, reviewed and tested the changes, and decided what to merge. I can walk through any part of this code.
