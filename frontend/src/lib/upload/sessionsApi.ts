import clientApi from "@/utils/clientApi";

// Client for the backend's browser-direct upload API (/api/upload/sessions).
// See mavenapt-backend docs/direct-uploads.md for the contract.

export type UploadKind = "SOURCE" | "TRAILER" | "POSTER";
export type UploadStatus = "INITIATED" | "COMPLETED" | "ABORTED" | "FAILED";

export interface UploadSession {
  uploadId: number;
  videoId: number;
  kind: UploadKind;
  status: UploadStatus;
  key: string;
  fileName: string;
  size: number;
  partSize: number;
  partCount: number;
  failureReason: string | null;
}

export interface UploadedPart {
  partNumber: number;
  eTag: string;
  size: number;
}

const MiB = 1024 * 1024;
const MIN_PART_SIZE = 5 * MiB;
const PREFERRED_PART_SIZE = 16 * MiB;
const MAX_PARTS = 10_000;

/**
 * Part size used for a file. Must be deterministic: Uppy slices the file with
 * it and the backend checks every part but the last has exactly this size.
 */
export function partSizeFor(fileSize: number): number {
  const minForPartLimit = Math.ceil(Math.ceil(fileSize / MAX_PARTS) / MiB) * MiB;
  return Math.max(PREFERRED_PART_SIZE, MIN_PART_SIZE, minForPartLimit);
}

export async function createDraft(): Promise<number> {
  const { data } = await clientApi.post<{ videoId: number }>(
    "/api/upload/drafts"
  );
  return data.videoId;
}

export async function startSession(
  params: {
    videoId: number;
    kind: UploadKind;
    fileName: string;
    contentType: string;
    size: number;
    partSize: number;
  },
  signal?: AbortSignal
): Promise<UploadSession> {
  const { data } = await clientApi.post<UploadSession>(
    "/api/upload/sessions",
    params,
    { signal }
  );
  return data;
}

export async function listOpenSessions(
  videoId: number
): Promise<UploadSession[]> {
  const { data } = await clientApi.get<UploadSession[]>(
    "/api/upload/sessions",
    { params: { videoId } }
  );
  return data;
}

export async function signPart(
  uploadId: string,
  partNumber: number,
  signal?: AbortSignal
): Promise<string> {
  const { data } = await clientApi.post<{ urls: Record<string, string> }>(
    `/api/upload/sessions/${uploadId}/parts/sign`,
    { partNumbers: [partNumber] },
    { signal }
  );
  const url = data.urls[String(partNumber)];
  if (!url) throw new Error(`No signed URL returned for part ${partNumber}`);
  return url;
}

export async function listParts(
  uploadId: string,
  signal?: AbortSignal
): Promise<UploadedPart[]> {
  const { data } = await clientApi.get<UploadedPart[]>(
    `/api/upload/sessions/${uploadId}/parts`,
    { signal }
  );
  return data;
}

export async function completeSession(
  uploadId: string,
  signal?: AbortSignal
): Promise<UploadSession> {
  const { data } = await clientApi.post<UploadSession>(
    `/api/upload/sessions/${uploadId}/complete`,
    null,
    { signal }
  );
  return data;
}

export async function abortSession(uploadId: string): Promise<void> {
  await clientApi.delete(`/api/upload/sessions/${uploadId}`);
}

/** Human-readable message from a backend ProblemDetail error, if any. */
export function problemMessage(err: unknown, fallback: string): string {
  const detail = (err as { response?: { data?: { detail?: unknown } } })
    ?.response?.data?.detail;
  if (typeof detail === "string" && detail.length > 0) return detail;
  if (err instanceof Error && err.message) return err.message;
  return fallback;
}
