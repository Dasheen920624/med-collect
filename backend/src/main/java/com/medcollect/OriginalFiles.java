package com.medcollect;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

@Component
class OriginalFiles {
    private static final Pattern MATERIAL_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern STORAGE_PATH = Pattern.compile("[0-9a-f]{2}/" + MATERIAL_ID.pattern()
            + "/original\\.[a-z]{2,6}");
    private static final String EXTRACTED_TEXT = "extracted.txt";

    private final Path root;

    OriginalFiles(@Value("${medcollect.original-dir}") String directory) {
        this.root = Path.of(directory).toAbsolutePath().normalize();
    }

    @PostConstruct
    void prepare() throws IOException {
        Files.createDirectories(root);
        if (!Files.isWritable(root)) throw new IOException("Original storage is not writable");
    }

    Path uploadDirectory() throws IOException {
        Path directory = Files.createDirectories(root.toRealPath().resolve(".uploads"));
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("Invalid upload directory");
        return directory;
    }

    String write(String materialId, String format, byte[] bytes, String extracted) throws IOException {
        return write(materialId, format, bytes, null, extracted);
    }

    String write(String materialId, String format, byte[] bytes, Path source, String extracted) throws IOException {
        if (!MATERIAL_ID.matcher(materialId).matches()) throw new IOException("Invalid material ID");
        String prefix = materialId.substring(0, 2);
        String fileName = "original." + extension(format);
        String relative = prefix + "/" + materialId + "/" + fileName;
        String text = extracted == null || extracted.isEmpty() ? null : extracted;

        Path base = root.toRealPath();
        Path shard = Files.createDirectories(base.resolve(prefix));
        if (!Files.isDirectory(shard, NOFOLLOW_LINKS)) throw new IOException("Invalid original storage directory");
        Path destination = shard.resolve(materialId);
        if (Files.exists(destination, NOFOLLOW_LINKS)) {
            Path existing = original(relative);
            boolean same = source == null ? Files.size(existing) == bytes.length && Arrays.equals(Files.readAllBytes(existing), bytes)
                    : Files.mismatch(existing, source) == -1;
            if (!same || !Objects.equals(text(relative), text)) {
                throw new IOException("Stored files do not match material " + materialId);
            }
            return relative;
        }

        Path stage = Files.createTempDirectory(shard, ".original-");
        try {
            Path stagedOriginal = stage.resolve(fileName);
            if (source == null) writeFile(stagedOriginal, bytes);
            else {
                moveAtomically(source, stagedOriginal);
                syncFile(stagedOriginal);
            }
            if (text != null) writeFile(stage.resolve(EXTRACTED_TEXT), text.getBytes(StandardCharsets.UTF_8));
            syncDirectory(stage);
            moveAtomically(stage, destination);
            syncDirectory(shard);
            syncDirectory(base);
        } finally {
            deleteFiles(stage, fileName);
        }
        return relative;
    }

    String text(String relative) throws IOException {
        Path file = original(relative).resolveSibling(EXTRACTED_TEXT);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Invalid extracted text file");
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    byte[] read(String relative) throws IOException {
        try (var input = Files.newInputStream(original(relative))) {
            byte[] bytes = input.readNBytes(DocumentReader.MAX_BYTES + 1);
            if (bytes.length == 0 || bytes.length > DocumentReader.MAX_BYTES) {
                throw new IOException("Stored original has an invalid size");
            }
            return bytes;
        }
    }

    void discard(String relative) throws IOException {
        if (relative == null || !STORAGE_PATH.matcher(relative).matches()) throw new IOException("Invalid original storage path");
        Path base = root.toRealPath();
        Path file = base.resolve(relative);
        Path shard = file.getParent().getParent();
        if (Files.notExists(shard, NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(shard, NOFOLLOW_LINKS)) throw new IOException("Invalid original storage directory");
        if (Files.notExists(file.getParent(), NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(file.getParent(), NOFOLLOW_LINKS) || !file.getParent().toRealPath().equals(file.getParent())) {
            throw new IOException("Invalid material storage directory");
        }
        deleteFiles(file.getParent(), file.getFileName().toString());
    }

    Path original(String relative) throws IOException {
        if (relative == null || !STORAGE_PATH.matcher(relative).matches()) {
            throw new IOException("Invalid original storage path");
        }
        Path file = root.toRealPath().resolve(relative);
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().equals(file)) {
            throw new IOException("Stored original is unavailable");
        }
        return file;
    }

    private static String extension(String format) {
        return switch (format) {
            case "PDF", "HTML", "DOC", "DOCX", "PNG", "JPG", "JPEG", "GIF", "BMP", "TXT", "CSV", "XLS", "XLSX" -> format.toLowerCase(Locale.ROOT);
            case "METADATA" -> "json";
            default -> "bin";
        };
    }

    private static void writeFile(Path file, byte[] bytes) throws IOException {
        Files.write(file, bytes, CREATE_NEW, WRITE);
        syncFile(file);
    }

    private static void syncFile(Path file) throws IOException {
        try (var channel = FileChannel.open(file, WRITE)) {
            channel.force(true);
        }
    }

    private static void moveAtomically(Path stage, Path destination) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                Files.move(stage, destination, ATOMIC_MOVE);
                return;
            } catch (AccessDeniedException e) {
                // Windows file scanners can hold the just-written staging directory briefly.
                if (attempt >= 3 || !System.getProperty("os.name", "").startsWith("Windows")) throw e;
                try { Thread.sleep(50L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("保存原件时操作已中断", interrupted);
                }
            }
        }
    }

    private static void syncDirectory(Path directory) throws IOException {
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            try (var channel = FileChannel.open(directory, READ)) {
                channel.force(true);
            }
        }
    }

    private static void deleteFiles(Path directory, String originalName) throws IOException {
        Files.deleteIfExists(directory.resolve(originalName));
        Files.deleteIfExists(directory.resolve(EXTRACTED_TEXT));
        Files.deleteIfExists(directory);
    }
}
