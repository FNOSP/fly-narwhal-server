package com.jankinwu.flynarwhal.core.data;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.*;

class MediaFileVersionTest {
    @TempDir Path directory;

    @Test
    void unchangedFileAndFileUriMatch() throws Exception {
        Path media = Files.writeString(directory.resolve("episode.mkv"), "original");
        MediaFileVersion version = MediaFileVersion.read(media.toString());
        assertTrue(version.stillMatches(media.toString()));
        assertTrue(version.stillMatches(media.toUri().toString()));
    }

    @Test
    void sizeChangeWithUnchangedTimestampIsDetected() throws Exception {
        Path media = Files.writeString(directory.resolve("episode.mkv"), "old");
        MediaFileVersion version = MediaFileVersion.read(media.toString());
        Files.writeString(media, "a different length");
        Files.setLastModifiedTime(media, version.modified());
        assertFalse(version.stillMatches(media.toString()));
    }

    @Test
    void replacementWithSameSizeAndTimestampIsDetectedByIdentity() throws Exception {
        Path media = Files.writeString(directory.resolve("episode.mkv"), "old");
        MediaFileVersion version = MediaFileVersion.read(media.toString());
        Path replacement = Files.writeString(directory.resolve("replacement.mkv"), "new");
        Files.setLastModifiedTime(replacement, version.modified());
        Files.move(replacement, media, StandardCopyOption.REPLACE_EXISTING);
        assertFalse(version.stillMatches(media.toString()));
    }

    @Test
    void timestampChangeAndUnavailableFileAreDetected() throws Exception {
        Path media = Files.writeString(directory.resolve("episode.mkv"), "old");
        MediaFileVersion version = MediaFileVersion.read(media.toString());
        Files.setLastModifiedTime(media, FileTime.fromMillis(version.modified().toMillis() + 1000));
        assertFalse(version.stillMatches(media.toString()));
        Files.delete(media);
        assertFalse(version.stillMatches(media.toString()));
    }
}
