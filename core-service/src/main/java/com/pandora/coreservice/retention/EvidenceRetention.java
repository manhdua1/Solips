package com.pandora.coreservice.retention;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

final class EvidenceRetention {
    static final String MARKER = ".solips-managed-evidence-v1";
    static final int SCAN_LIMIT = 4096;
    private static final Pattern EVIDENCE_NAME = Pattern.compile("evidence-[0-9a-f]{32}\\.(jpg|png)");

    enum Status { COMPLETE, BATCH_LIMIT, SCAN_LIMIT, UNMANAGED, UNSUPPORTED, UNAVAILABLE }

    record Batch(Status status, int scanned, int deleted, int errors) {}

    private final Path root;
    private final Duration maxAge;
    private final int batchSize;

    EvidenceRetention(Path root, Duration maxAge, int batchSize) {
        if (!root.isAbsolute() || !root.equals(root.normalize()) || root.getNameCount() == 0
                || root.getNameCount() > 32) {
            throw new IllegalArgumentException("Evidence retention needs a normalized absolute non-root directory");
        }
        if (maxAge.compareTo(Duration.ofHours(1)) < 0 || maxAge.compareTo(Duration.ofDays(365)) > 0
                || batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Evidence retention age or batch size is out of range");
        }
        this.root = root;
        this.maxAge = maxAge;
        this.batchSize = batchSize;
    }

    Batch run(Instant now) {
        var progress = new Progress();
        if (!"/".equals(root.getRoot().toString())) {
            return progress.result(Status.UNSUPPORTED);
        }
        try (DirectoryStream<Path> anchor = Files.newDirectoryStream(root.getRoot())) {
            var status = anchor instanceof SecureDirectoryStream<Path> secure
                    ? descend(secure, 0, now.minus(maxAge), progress) : Status.UNSUPPORTED;
            return progress.result(status);
        } catch (UnsupportedOperationException e) {
            return progress.result(Status.UNSUPPORTED);
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            progress.errors++;
            return progress.result(Status.UNAVAILABLE);
        }
    }

    private Status descend(SecureDirectoryStream<Path> parent, int component, Instant cutoff, Progress progress)
            throws IOException {
        if (component == root.getNameCount()) {
            return clean(parent, cutoff, progress);
        }
        // Anchor each component to its opened parent; never follow a symlink or reopen by absolute path.
        try (var directory = parent.newDirectoryStream(root.getName(component), LinkOption.NOFOLLOW_LINKS)) {
            return descend(directory, component + 1, cutoff, progress);
        }
    }

    Batch clean(SecureDirectoryStream<Path> directory, Instant cutoff) throws IOException {
        var progress = new Progress();
        return progress.result(clean(directory, cutoff, progress));
    }

    private Status clean(SecureDirectoryStream<Path> directory, Instant cutoff, Progress progress) throws IOException {
        var marker = attributes(directory, root.getFileSystem().getPath(MARKER));
        if (marker == null || !marker.isRegularFile() || marker.size() != 0) {
            return Status.UNMANAGED;
        }
        var entries = directory.iterator();
        while (progress.scanned < SCAN_LIMIT && progress.attempted < batchSize && entries.hasNext()) {
            var name = entries.next().getFileName();
            progress.scanned++;
            if (name == null || !EVIDENCE_NAME.matcher(name.toString()).matches()) {
                continue;
            }
            try {
                var candidate = attributes(directory, name);
                if (expired(candidate, cutoff)) {
                    var current = attributes(directory, name);
                    if (expired(current, cutoff) && Objects.equals(candidate.fileKey(), current.fileKey())) {
                        progress.attempted++;
                        directory.deleteFile(name);
                        progress.deleted++;
                    }
                }
            } catch (NoSuchFileException e) {
                // Another cleanup already removed it.
            } catch (IOException | SecurityException e) {
                progress.errors++;
            }
        }
        if (progress.attempted == batchSize) {
            return Status.BATCH_LIMIT;
        }
        return progress.scanned == SCAN_LIMIT ? Status.SCAN_LIMIT : Status.COMPLETE;
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory, Path name) throws IOException {
        var view = directory.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new UnsupportedOperationException();
        }
        try {
            return view.readAttributes();
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private static boolean expired(BasicFileAttributes attributes, Instant cutoff) {
        return attributes != null && attributes.isRegularFile() && attributes.fileKey() != null
                && attributes.lastModifiedTime().toInstant().isBefore(cutoff);
    }

    private static final class Progress {
        private int scanned;
        private int attempted;
        private int deleted;
        private int errors;

        private Batch result(Status status) {
            return new Batch(status, scanned, deleted, errors);
        }
    }
}
