package com.mavenapt.controller;

import com.mavenapt.dto.UploadSessionDtos.DraftResponse;
import com.mavenapt.dto.UploadSessionDtos.SignPartsRequest;
import com.mavenapt.dto.UploadSessionDtos.SignPartsResponse;
import com.mavenapt.dto.UploadSessionDtos.StartUploadRequest;
import com.mavenapt.dto.UploadSessionDtos.UploadSessionResponse;
import com.mavenapt.dto.UploadSessionDtos.UploadedPartResponse;
import com.mavenapt.security.CurrentUserService;
import com.mavenapt.service.UploadSessionService;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * Browser-direct resumable uploads.
 *
 * <ol>
 *   <li>POST /drafts creates the video so other wizard steps can run in parallel.</li>
 *   <li>POST /sessions starts (or resumes) a multipart upload.</li>
 *   <li>POST /sessions/{id}/parts/sign returns signed PUT URLs; the browser
 *       uploads each part straight to storage.</li>
 *   <li>GET /sessions/{id}/parts lists parts already stored, for resuming.</li>
 *   <li>POST /sessions/{id}/complete assembles and verifies the file.</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/upload")
public class UploadSessionController {
  @Autowired
  private UploadSessionService uploadSessionService;

  @Autowired
  private CurrentUserService currentUserService;

  @PostMapping("/drafts")
  public ResponseEntity<DraftResponse> createDraft(Authentication authentication) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity
      .status(HttpStatus.CREATED)
      .body(new DraftResponse(uploadSessionService.createDraft(userId).getId()));
  }

  @PostMapping("/sessions")
  public ResponseEntity<UploadSessionResponse> start(
    @RequestBody StartUploadRequest request,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      UploadSessionResponse.of(uploadSessionService.start(userId, request))
    );
  }

  /** Open uploads for a video, so a reloaded page can offer to resume them. */
  @GetMapping("/sessions")
  public ResponseEntity<List<UploadSessionResponse>> listActive(
    @RequestParam Long videoId,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      uploadSessionService
        .listActive(userId, videoId)
        .stream()
        .map(UploadSessionResponse::of)
        .toList()
    );
  }

  @GetMapping("/sessions/{uploadId}")
  public ResponseEntity<UploadSessionResponse> get(
    @PathVariable Long uploadId,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      UploadSessionResponse.of(uploadSessionService.get(userId, uploadId))
    );
  }

  @PostMapping("/sessions/{uploadId}/parts/sign")
  public ResponseEntity<SignPartsResponse> signParts(
    @PathVariable Long uploadId,
    @RequestBody SignPartsRequest request,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      new SignPartsResponse(
        uploadSessionService.signParts(
          userId,
          uploadId,
          request != null ? request.partNumbers() : null
        )
      )
    );
  }

  @GetMapping("/sessions/{uploadId}/parts")
  public ResponseEntity<List<UploadedPartResponse>> listParts(
    @PathVariable Long uploadId,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      uploadSessionService
        .listParts(userId, uploadId)
        .stream()
        .map(p -> new UploadedPartResponse(p.partNumber(), p.eTag(), p.size()))
        .toList()
    );
  }

  @PostMapping("/sessions/{uploadId}/complete")
  public ResponseEntity<UploadSessionResponse> complete(
    @PathVariable Long uploadId,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    return ResponseEntity.ok(
      UploadSessionResponse.of(uploadSessionService.complete(userId, uploadId))
    );
  }

  @DeleteMapping("/sessions/{uploadId}")
  public ResponseEntity<Void> abort(
    @PathVariable Long uploadId,
    Authentication authentication
  ) {
    Long userId = currentUserService.requireUserId(authentication);
    uploadSessionService.abort(userId, uploadId);
    return ResponseEntity.noContent().build();
  }
}
