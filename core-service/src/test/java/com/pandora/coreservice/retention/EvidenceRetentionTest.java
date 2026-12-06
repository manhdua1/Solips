package com.pandora.coreservice.retention;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

import static com.pandora.coreservice.retention.EvidenceRetention.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class EvidenceRetentionTest {
    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");
    private static final Duration MAX_AGE = Duration.ofDays(7);
    private static final Instant CUTOFF = NOW.minus(MAX_AGE);
    private static final Instant EXPIRED = CUTOFF.minusSeconds(1);
    private static final String PREFIX = "evidence-0123456789abcdef0123456789abcde";

    @TempDir(factory = WorkspaceTempDir.class)
    Path workspace;

    @Test
    void rejectsRelativeOrNonNormalizedRootsAndUnsafeLimits() {
        assertThrows(IllegalArgumentException.class, () -> retention(Path.of("relative"), 1));
        assertThrows(IllegalArgumentException.class, () -> retention(workspace.resolve(".."), 1));
        assertThrows(IllegalArgumentException.class, () -> retention(workspace.getRoot(), 1));
        assertThrows(IllegalArgumentException.class, () -> retention(workspace, 1001));
        assertThrows(IllegalArgumentException.class, () -> new EvidenceRetention(workspace, Duration.ZERO, 1));
    }

    @Test
    void unsupportedProviderFailsClosed() throws IOException {
        try (var stream = Files.newDirectoryStream(workspace)) {
            assumeTrue(!(stream instanceof SecureDirectoryStream<?>));
        }
        Files.createFile(workspace.resolve(EvidenceRetention.MARKER));
        var old = fixture(workspace, PREFIX + "0.jpg", EXPIRED);
        assertEquals(new EvidenceRetention.Batch(UNSUPPORTED, 0, 0, 0), retention(workspace, 1).run(NOW));
        assertTrue(Files.exists(old));
    }

    @Test
    void cleansOnlyExpiredManagedFilesWithBoundedIdempotentRuns() throws IOException {
        try (var stream = Files.newDirectoryStream(workspace)) {
            assumeTrue(stream instanceof SecureDirectoryStream<?> && "/".equals(workspace.getRoot().toString()));
        }
        var root = Files.createDirectory(workspace.resolve("managed"));
        var first = fixture(root, PREFIX + "0.jpg", EXPIRED);
        var second = fixture(root, PREFIX + "1.png", EXPIRED);
        var fresh = fixture(root, PREFIX + "2.jpg", CUTOFF);
        var unrelated = fixture(root, "notes.jpg", EXPIRED);
        var nested = fixture(Files.createDirectory(root.resolve(PREFIX + "3.jpg")), PREFIX + "4.jpg", EXPIRED);
        var outside = fixture(workspace, PREFIX + "5.jpg", EXPIRED);
        var link = Files.createSymbolicLink(root.resolve(PREFIX + "6.jpg"), outside);
        var linkedRoot = Files.createSymbolicLink(workspace.resolve("linked"), root);

        var retention = retention(root, 1);
        assertEquals(UNMANAGED, retention.run(NOW).status());
        var marker = Files.createSymbolicLink(root.resolve(EvidenceRetention.MARKER), outside);
        assertEquals(UNMANAGED, retention.run(NOW).status());
        Files.delete(marker);
        Files.createFile(marker);
        assertEquals(UNAVAILABLE, retention(linkedRoot, 1).run(NOW).status());
        assertEquals(UNAVAILABLE, retention(linkedRoot.resolve("nested"), 1).run(NOW).status());
        assertEquals(1, retention.run(NOW).deleted());
        assertEquals(1, retention.run(NOW).deleted());
        assertEquals(0, retention.run(NOW).deleted());
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
        for (var path : List.of(fresh, unrelated, nested, outside, link, marker)) {
            assertTrue(Files.exists(path));
        }
    }

    @Test
    void deletesOnlyExpiredDirectRegularFilesSupportedByTheProvider() throws IOException {
        var directory = managedDirectory();
        var old = Path.of(PREFIX + "0.jpg");
        var atCutoff = Path.of(PREFIX + "1.png");
        var link = Path.of(PREFIX + "2.jpg");
        var unrelated = Path.of("unrelated.jpg");
        when(directory.iterator()).thenReturn(List.of(workspace.resolve(old), atCutoff, link, unrelated).iterator());
        attributes(directory, old, regular("old", EXPIRED));
        attributes(directory, atCutoff, regular("atCutoff", CUTOFF));
        attributes(directory, link, mock(BasicFileAttributes.class));

        assertEquals(new EvidenceRetention.Batch(COMPLETE, 4, 1, 0),
                retention(workspace, 2).clean(directory, CUTOFF));
        verify(directory).deleteFile(old);
        verify(directory, never()).deleteFile(atCutoff);
        verify(directory, never()).deleteFile(link);
        verify(directory, never()).getFileAttributeView(eq(unrelated), eq(BasicFileAttributeView.class), any());
    }

    @Test
    void verifiesIdentityAndBoundsDeleteAttemptsEvenOnFailure() throws IOException {
        var directory = managedDirectory();
        var replaced = Path.of(PREFIX + "0.jpg");
        var failed = Path.of(PREFIX + "1.jpg");
        var deferred = Path.of(PREFIX + "2.jpg");
        when(directory.iterator()).thenReturn(List.of(workspace.resolve(replaced), failed, deferred).iterator());
        attributes(directory, replaced, regular("first", EXPIRED), regular("replacement", EXPIRED));
        attributes(directory, failed, regular("second", EXPIRED));
        doThrow(new IOException("do not log filenames")).when(directory).deleteFile(failed);

        assertEquals(new EvidenceRetention.Batch(BATCH_LIMIT, 2, 0, 1),
                retention(workspace, 1).clean(directory, CUTOFF));
        verify(directory, never()).deleteFile(replaced);
        verify(directory).deleteFile(failed);
        verify(directory, never()).getFileAttributeView(eq(deferred), eq(BasicFileAttributeView.class), any());
    }

    @Test
    void scansAtMostTheEntryLimitEvenWhenNothingIsEligible() throws IOException {
        var directory = managedDirectory();
        var unrelated = Path.of("unrelated");
        when(directory.iterator()).thenReturn(Collections.nCopies(EvidenceRetention.SCAN_LIMIT + 1, unrelated).iterator());
        assertEquals(new EvidenceRetention.Batch(SCAN_LIMIT, EvidenceRetention.SCAN_LIMIT, 0, 0),
                retention(workspace, 1).clean(directory, CUTOFF));
        verify(directory, never()).deleteFile(any());
    }

    private static EvidenceRetention retention(Path root, int limit) {
        return new EvidenceRetention(root, MAX_AGE, limit);
    }

    private static Path fixture(Path root, String name, Instant time) throws IOException {
        return Files.setLastModifiedTime(Files.createFile(root.resolve(name)), FileTime.from(time));
    }

    @SuppressWarnings("unchecked")
    private static SecureDirectoryStream<Path> managedDirectory() throws IOException {
        var directory = (SecureDirectoryStream<Path>) mock(SecureDirectoryStream.class);
        attributes(directory, Path.of(EvidenceRetention.MARKER), regular("marker", EXPIRED));
        return directory;
    }

    private static void attributes(SecureDirectoryStream<Path> directory, Path name, BasicFileAttributes first,
                                   BasicFileAttributes... following) throws IOException {
        var view = mock(BasicFileAttributeView.class);
        when(directory.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(view);
        when(view.readAttributes()).thenReturn(first, following);
    }

    private static BasicFileAttributes regular(String key, Instant modified) {
        var attributes = mock(BasicFileAttributes.class);
        when(attributes.isRegularFile()).thenReturn(true);
        when(attributes.fileKey()).thenReturn(key);
        when(attributes.lastModifiedTime()).thenReturn(FileTime.from(modified));
        return attributes;
    }

    public static final class WorkspaceTempDir implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext elementContext, ExtensionContext extensionContext)
                throws IOException {
            return Files.createTempDirectory(Path.of("").toAbsolutePath(), ".retention-test-");
        }
    }
}
