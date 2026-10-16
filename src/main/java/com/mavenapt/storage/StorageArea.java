package com.mavenapt.storage;

/** Top-level key prefixes inside the single media bucket. */
public enum StorageArea {
  VIDEOS("videos"),
  TRAILERS("trailers"),
  POSTERS("posters"),
  AVATARS("avatars"),
  FRAMES("frames"),
  METADATA("metadata");

  private final String prefix;

  StorageArea(String prefix) {
    this.prefix = prefix;
  }

  public String prefix() {
    return prefix;
  }
}
