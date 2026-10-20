package com.mavenapt.storage;

import static com.mavenapt.storage.CacheControls.IMMUTABLE;

/**
 * Top-level key prefixes. Public areas live in the public bucket (served from
 * a CDN domain); private areas live in the private bucket and are only
 * readable through short-lived signed URLs.
 */
public enum StorageArea {
  VIDEOS("videos", false, null),
  // Encrypted HLS renditions of a film: streams/<streamToken>/<rendition>/...
  STREAMS("streams", false, null),
  TRAILERS("trailers", true, IMMUTABLE),
  POSTERS("posters", true, IMMUTABLE),
  AVATARS("avatars", true, IMMUTABLE),
  // Frame keys are reused when a trailer's frames are re-extracted; same content.
  FRAMES("frames", true, IMMUTABLE),
  // Regenerated in place when a video is re-published, so cache briefly.
  METADATA("metadata", true, "public, max-age=300");

  private final String prefix;
  private final boolean publicRead;
  private final String cacheControl;

  StorageArea(String prefix, boolean publicRead, String cacheControl) {
    this.prefix = prefix;
    this.publicRead = publicRead;
    this.cacheControl = cacheControl;
  }

  /**
   * Cache-Control stored on uploaded objects. Most public keys contain a random
   * UUID and never change, so browsers and the CDN may keep them for a year.
   */
  public String cacheControl() {
    return cacheControl;
  }

  public String prefix() {
    return prefix;
  }

  public boolean isPublic() {
    return publicRead;
  }

  /** The area a key belongs to, from its first path segment. */
  public static StorageArea ofKey(String key) {
    if (key != null) {
      int slash = key.indexOf('/');
      String first = slash > 0 ? key.substring(0, slash) : key;
      for (StorageArea area : values()) {
        if (area.prefix.equals(first)) return area;
      }
    }
    throw new IllegalArgumentException("Unknown storage key: " + key);
  }

  public static boolean isKnownKey(String key) {
    try {
      ofKey(key);
      return key.indexOf('/') > 0;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
