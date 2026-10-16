package com.mavenapt.storage;

import java.util.UUID;

/** Builds object keys. Keys are always server-generated, never client-supplied. */
public final class StorageKeys {

  private StorageKeys() {}

  /** e.g. videos/3f2c...e1.mp4 */
  public static String newObject(StorageArea area, String originalFilename) {
    return area.prefix() + "/" + UUID.randomUUID() + extension(originalFilename);
  }

  /** e.g. trailers/3f2c...e1.mp4, for a file name the server already generated. */
  public static String file(StorageArea area, String fileName) {
    return area.prefix() + "/" + fileName;
  }

  /** e.g. frames/3f2c...e1/42.jpg */
  public static String inFolder(StorageArea area, String folder, String fileName) {
    return area.prefix() + "/" + folder + "/" + fileName;
  }

  /** e.g. metadata/3f2c...e1/ (trailing slash, for ERC-1155 base URIs). */
  public static String folder(StorageArea area, String folder) {
    return area.prefix() + "/" + folder + "/";
  }

  /** Lower-cased extension including the dot, or "" if missing or odd. */
  public static String extension(String filename) {
    if (filename == null) return "";
    int dot = filename.lastIndexOf('.');
    if (dot < 0 || dot == filename.length() - 1) return "";
    String ext = filename.substring(dot).toLowerCase();
    return ext.matches("\\.[a-z0-9]{1,8}") ? ext : "";
  }

  public static String contentType(String filename) {
    switch (extension(filename)) {
      case ".mp4":
      case ".m4v":
        return "video/mp4";
      case ".mov":
        return "video/quicktime";
      case ".webm":
        return "video/webm";
      case ".mkv":
        return "video/x-matroska";
      case ".jpg":
      case ".jpeg":
        return "image/jpeg";
      case ".png":
        return "image/png";
      case ".webp":
        return "image/webp";
      case ".gif":
        return "image/gif";
      case ".json":
        return "application/json";
      default:
        return "application/octet-stream";
    }
  }
}
