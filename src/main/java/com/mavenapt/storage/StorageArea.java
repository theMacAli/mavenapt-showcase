package com.mavenapt.storage;

/**
 * Top-level key prefixes. Public areas live in the public bucket (served from
 * a CDN domain); private areas live in the private bucket and are only
 * readable through short-lived signed URLs.
 */
public enum StorageArea {
  VIDEOS("videos", false),
  TRAILERS("trailers", true),
  POSTERS("posters", true),
  AVATARS("avatars", true),
  FRAMES("frames", true),
  METADATA("metadata", true);

  private final String prefix;
  private final boolean publicRead;

  StorageArea(String prefix, boolean publicRead) {
    this.prefix = prefix;
    this.publicRead = publicRead;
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
