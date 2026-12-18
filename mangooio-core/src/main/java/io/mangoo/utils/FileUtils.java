package io.mangoo.utils;

import io.mangoo.constants.Required;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.util.Strings;
import org.apache.tika.Tika;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.util.Objects;

public final class FileUtils {
    private static final Logger LOG = LogManager.getLogger(FileUtils.class);
    private static final String [] UNITS = new String[] { "B", "kB", "MB", "GB", "TB" };
    private static final int CONVERSION = 1024;
    private static final Tika TIKA = new Tika();
    private static final ThreadLocal<DecimalFormat> DF = ThreadLocal.withInitial(() -> new DecimalFormat("#,##0.#"));
    private static final long MAX_READ_SIZE = 10 * 1024 * 1024;

    private FileUtils() {}

    public static String getMimeType(byte[] data) {
        Objects.requireNonNull(data, Required.DATA);
        return TIKA.detect(data);
    }

    public static String getMimeType(InputStream data) {
        Objects.requireNonNull(data, Required.DATA);
        try {
            return TIKA.detect(data);
        } catch (IOException e) {
            return null;
        }
    }

    public static void closeQuietly(final Closeable closeable) {
        try {
            if (closeable != null) {
                closeable.close();
            }
        } catch (final IOException e) {
            LOG.error("Failed to close resource quietly", e);
        }
    }

    public static String readableFileSize(long size) {
        if (size <= 0) {
            return "0";
        }

        int index = 0;
        double value = size;
        while (value >= CONVERSION && index < UNITS.length - 1) {
            value /= CONVERSION;
            index++;
        }
        return DF.get().format(value) + " " + UNITS[index];
    }

    /**
     * Returns an empty string if the file cannot be read.
     */
    public static String readFileToString(Path path) {
        Objects.requireNonNull(path, Required.PATH);

        try {
            if (Files.size(path) > MAX_READ_SIZE) {
                LOG.warn("File too large to read into string: {}", path);
                return Strings.EMPTY;
            }
            return Files.readString(path);
        } catch (IOException e) {
            // An unreadable file yields an empty string
        }

        return Strings.EMPTY;
    }

    /**
     * Returns an empty string if the file cannot be read.
     */
    public static String readFileToString(String path) {
        Argument.requireNonBlank(path, Required.PATH);

        return readFileToString(Path.of(path));
    }
}
