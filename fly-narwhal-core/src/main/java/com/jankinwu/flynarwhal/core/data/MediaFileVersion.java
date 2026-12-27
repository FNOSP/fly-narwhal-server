package com.jankinwu.flynarwhal.core.data;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

/** File identity captured before analysis and checked again before committing results. */
public record MediaFileVersion(long size, FileTime modified, Object fileKey) {
    /** Reads regular-file metadata without modifying or opening the media for writing. */
    public static MediaFileVersion read(String mediaPath) throws IOException {
        if (mediaPath == null || mediaPath.isBlank()) {
            throw new IOException("Media path is empty");
        }
        Path path = mediaPath.startsWith("file:") ? Path.of(URI.create(mediaPath)) : Path.of(mediaPath);
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) {
            throw new IOException("Media is not a regular file: " + mediaPath);
        }
        return new MediaFileVersion(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey());
    }

    /** Missing or unreachable media is not considered unchanged. */
    public boolean stillMatches(String mediaPath) {
        try {
            return equals(read(mediaPath));
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }
}
