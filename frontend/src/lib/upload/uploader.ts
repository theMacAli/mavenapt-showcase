"use client";

import Uppy from "@uppy/core";
import AwsS3 from "@uppy/aws-s3";
import { useDirectUploadStore } from "@/lib/store/useDirectUploadStore";
import { error as logError, log } from "@/utils/logger";
import {
  abortSession,
  completeSession,
  listOpenSessions,
  listParts,
  partSizeFor,
  problemMessage,
  signPart,
  startSession,
  type UploadKind,
  type UploadSession,
} from "./sessionsApi";

// Browser-direct, resumable uploads to object storage.
//
// One Uppy instance per upload slot (source video, trailer, poster), kept at
// module scope so an upload keeps running while the user moves around the
// app. Parts go straight to storage through signed URLs; the backend only
// signs parts and verifies the assembled file. The file stays in memory for
// the life of the tab, so a failed upload (dropped connection) is retried
// from the parts already stored without picking the file again.

type UploadMeta = { kind: UploadKind; videoId: number };
type UploadBody = Record<string, never>;
type UploadUppy = Uppy<UploadMeta, UploadBody>;

const instances = new Map<UploadKind, UploadUppy>();
// Verified session from the last completion, per slot (one file per slot).
const completedSessions = new Map<UploadKind, UploadSession>();
const pending = new Map<
  UploadKind,
  { resolve: (s: UploadSession) => void; reject: (e: Error) => void }
>();

// Server sessions the user explicitly cancelled. Uppy also "aborts" after any
// failed request (including a failed completion); those must stay open on the
// server so the upload can resume instead of starting over.
const cancelledUploadIds = new Set<string>();

/**
 * Re-throws an API error in the shape Uppy's retry logic understands:
 * network failures and 5xx are retried; 4xx (validation) are not.
 */
function asUppyError(err: unknown, fallback: string): Error {
  const status =
    (err as { response?: { status?: number } })?.response?.status ?? 0;
  const wrapped = new Error(problemMessage(err, fallback)) as Error & {
    source?: { status: number };
  };
  // Uppy retries a bare 400; ours are deterministic rejections, so report 422.
  wrapped.source = { status: status === 400 ? 422 : status };
  return wrapped;
}

/** No HTTP status (or a gateway error) means the request never got a real answer. */
function isNetworkFailure(err: unknown): boolean {
  if (typeof navigator !== "undefined" && !navigator.onLine) return true;
  const e = err as { source?: { status?: number }; request?: { status?: number } };
  const status = e?.source?.status ?? e?.request?.status ?? 0;
  return status === 0 || status === 502 || status === 503 || status === 504;
}

function store() {
  return useDirectUploadStore.getState();
}

function getUppy(kind: UploadKind): UploadUppy {
  const existing = instances.get(kind);
  if (existing) return existing;

  const uppy: UploadUppy = new Uppy<UploadMeta, UploadBody>({
    id: `mavenapt-${kind.toLowerCase()}`,
    autoProceed: false,
    allowMultipleUploadBatches: true,
    restrictions: { maxNumberOfFiles: 1 },
  });

  uppy.use(AwsS3, {
    shouldUseMultipart: true,
    limit: 4,
    retryDelays: [0, 1000, 3000, 5000, 10000, 20000],
    getChunkSize: (file) => partSizeFor(file.size),

    createMultipartUpload: async (file) => {
      try {
        const session = await startSession({
          videoId: Number(file.meta.videoId),
          kind,
          fileName: file.name ?? "upload",
          contentType: file.type || "application/octet-stream",
          size: file.size ?? 0,
          partSize: partSizeFor(file.size ?? 0),
        });
        return { uploadId: String(session.uploadId), key: session.key };
      } catch (err) {
        throw asUppyError(err, "Could not start upload");
      }
    },

    signPart: async (_file, { uploadId, partNumber, signal }) => {
      try {
        return { method: "PUT", url: await signPart(uploadId, partNumber, signal) };
      } catch (err) {
        throw asUppyError(err, "Could not sign upload part");
      }
    },

    listParts: async (_file, { uploadId, signal }) => {
      try {
        const parts = await listParts(String(uploadId), signal);
        return parts.map((p) => ({
          PartNumber: p.partNumber,
          Size: p.size,
          ETag: p.eTag,
        }));
      } catch (err) {
        throw asUppyError(err, "Could not list uploaded parts");
      }
    },

    completeMultipartUpload: async (_file, { uploadId, signal }) => {
      store().update(kind, { phase: "verifying", progress: 100 });
      try {
        const session = await completeSession(uploadId, signal);
        completedSessions.set(kind, session);
        return {};
      } catch (err) {
        throw asUppyError(err, "Upload could not be verified");
      }
    },

    abortMultipartUpload: async (_file, { uploadId }) => {
      if (!uploadId) return;
      if (!cancelledUploadIds.delete(uploadId)) {
        log(`Keeping ${kind} upload ${uploadId} open so it can resume`);
        return;
      }
      try {
        await abortSession(uploadId);
      } catch (err) {
        logError("Abort failed", err);
      }
    },
  });

  uppy.on("upload-progress", (file, progress) => {
    if (!file || !progress.bytesTotal) return;
    const percent = Math.floor((progress.bytesUploaded / progress.bytesTotal) * 100);
    // The last percent is reserved for server-side verification.
    store().update(kind, { progress: Math.min(percent, 99) });
  });

  uppy.on("upload-success", () => {
    const session = completedSessions.get(kind);
    store().update(kind, { phase: "completed", progress: 100, error: null, retryWhenOnline: false });
    log(`${kind} upload completed`, session);
    if (session) pending.get(kind)?.resolve(session);
    pending.delete(kind);
  });

  uppy.on("upload-error", (_file, err) => {
    const network = isNetworkFailure(err);
    const message = network
      ? "Connection lost. The upload continues when you are back online."
      : err?.message || "Upload failed";
    store().update(kind, { phase: "error", error: message, retryWhenOnline: network });
    // Network failures keep the promise pending: the upload is retried.
    if (!network) {
      pending.get(kind)?.reject(new Error(message));
      pending.delete(kind);
    }
  });

  instances.set(kind, uppy);
  return uppy;
}

/**
 * Uploads `file` for the given draft slot and resolves with the verified
 * session. If an unfinished upload of the same file exists on the server, it
 * resumes from the parts already stored.
 */
export async function startDirectUpload(
  kind: UploadKind,
  videoId: number,
  file: File
): Promise<UploadSession> {
  const uppy = getUppy(kind);
  // One file per slot. This only clears the local Uppy state: the server
  // resumes the open session if this is the same file, or replaces it if not.
  uppy.cancelAll();
  // Mark the slot busy right away, so pages never see this draft without its upload.
  store().update(kind, {
    phase: "uploading",
    videoId,
    fileName: file.name,
    size: file.size,
    progress: 0,
    error: null,
    retryWhenOnline: false,
  });

  try {
    const fileId = uppy.addFile({
      name: file.name,
      type: file.type,
      data: file,
      meta: { kind, videoId },
    });

    const resumable = await findResumableSession(kind, videoId, file);
    if (resumable) {
      // Makes Uppy call listParts and skip parts already in storage.
      uppy.setFileState(fileId, {
        s3Multipart: { uploadId: String(resumable.uploadId), key: resumable.key },
      } as never);
      log(`Resuming ${kind} upload ${resumable.uploadId}`);
    }
  } catch (err) {
    // Nothing started (e.g. Uppy refused the file): free the slot, or it stays
    // "uploading" for ever and closing the tab would discard the draft.
    uppy.cancelAll();
    store().update(kind, {
      phase: "idle",
      videoId: null,
      fileName: null,
      size: 0,
      progress: 0,
      error: null,
      retryWhenOnline: false,
    });
    throw err;
  }

  const done = new Promise<UploadSession>((resolve, reject) => {
    pending.set(kind, { resolve, reject });
  });
  uppy.upload().catch((err: unknown) => {
    store().update(kind, {
      phase: "error",
      error: problemMessage(err, "Upload failed"),
      retryWhenOnline: isNetworkFailure(err),
    });
  });
  return done;
}

async function findResumableSession(
  kind: UploadKind,
  videoId: number,
  file: File
): Promise<UploadSession | undefined> {
  try {
    const open = await listOpenSessions(videoId);
    return open.find(
      (s) =>
        s.kind === kind &&
        s.fileName === file.name &&
        s.size === file.size &&
        s.partSize === partSizeFor(file.size)
    );
  } catch (err) {
    logError("Could not look up resumable uploads", err);
    return undefined;
  }
}

export function pauseOrResumeUpload(kind: UploadKind): void {
  const uppy = instances.get(kind);
  const file = uppy?.getFiles()[0];
  if (!uppy || !file) return;
  const paused = uppy.pauseResume(file.id);
  store().update(kind, { phase: paused ? "paused" : "uploading" });
}

/** Retries a failed upload from the parts already stored. */
export function retryUpload(kind: UploadKind): boolean {
  const uppy = instances.get(kind);
  const file = uppy?.getFiles()[0];
  if (!uppy || !file) return false;
  store().update(kind, { phase: "uploading", error: null, retryWhenOnline: false });
  uppy.retryUpload(file.id).catch(() => {
    // upload-error already updated the store
  });
  return true;
}

/** Retries every upload that failed because the connection dropped. */
export function retryUploadsAfterReconnect(): void {
  const { uploads } = store();
  (Object.keys(uploads) as UploadKind[]).forEach((kind) => {
    if (uploads[kind].phase === "error" && uploads[kind].retryWhenOnline) {
      log(`Back online: retrying ${kind} upload`);
      retryUpload(kind);
    }
  });
}

/**
 * Stops the slot's upload. With `abortOnServer` (default) the server session
 * is aborted too; pass false when the server already did it (draft deleted).
 */
export function cancelUpload(kind: UploadKind, { abortOnServer = true } = {}): void {
  const uppy = instances.get(kind);
  for (const file of uppy?.getFiles() ?? []) {
    // Set by the S3 plugin once the server session exists (not in Uppy's types).
    const uploadId = (file as { s3Multipart?: { uploadId?: string } })
      .s3Multipart?.uploadId;
    if (uploadId && abortOnServer) cancelledUploadIds.add(uploadId);
  }
  uppy?.cancelAll();
  pending.get(kind)?.reject(new Error("Upload cancelled"));
  pending.delete(kind);
  store().update(kind, {
    phase: "idle",
    videoId: null,
    fileName: null,
    size: 0,
    progress: 0,
    error: null,
    retryWhenOnline: false,
  });
}

