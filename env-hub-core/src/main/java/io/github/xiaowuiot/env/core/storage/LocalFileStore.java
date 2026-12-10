package io.github.xiaowuiot.env.core.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 本地目录存储。先写临时文件再原子改名，写到一半崩溃不会留下半个文件；键严格校验，防止路径穿越。
 */
public final class LocalFileStore implements FileStore {

    private static final Pattern KEY = Pattern.compile("[a-z0-9-]{1,32}/\\d{8}/[A-Za-z0-9-]{1,64}(\\.[a-z0-9]{1,8})?");
    private static final Pattern CATEGORY = Pattern.compile("[a-z0-9-]{1,32}");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final Path root;
    private final ZoneId zone;

    public LocalFileStore(Path root, ZoneId zone) throws IOException {
        this.root = Files.createDirectories(root).toRealPath();
        this.zone = zone;
    }

    @Override
    public String put(String category, String fileName, InputStream content, long size) throws IOException {
        if (!CATEGORY.matcher(category).matches()) {
            throw new IllegalArgumentException(io.github.xiaowuiot.env.core.i18n.Messages.get("core.file.categoryInvalid", category));
        }
        String key = category + "/" + LocalDate.now(zone).format(DAY) + "/" + UUID.randomUUID() + extension(fileName);
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
        try {
            Files.copy(content, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return key;
    }

    @Override
    public Optional<InputStream> open(String key) throws IOException {
        Path p = resolve(key);
        return Files.isRegularFile(p) ? Optional.of(Files.newInputStream(p)) : Optional.empty();
    }

    @Override
    public Optional<Long> size(String key) throws IOException {
        Path p = resolve(key);
        return Files.isRegularFile(p) ? Optional.of(Files.size(p)) : Optional.empty();
    }

    @Override
    public boolean delete(String key) throws IOException {
        return Files.deleteIfExists(resolve(key));
    }

    private Path resolve(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(io.github.xiaowuiot.env.core.i18n.Messages.get("core.file.keyInvalid", key));
        }
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) {
            throw new IllegalArgumentException(io.github.xiaowuiot.env.core.i18n.Messages.get("core.file.keyInvalid", key));
        }
        return p;
    }

    private static String extension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.matches("[a-z0-9]{1,8}") ? "." + ext : "";
    }
}
