package io.mangoo.utils;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.fasterxml.uuid.impl.TimeBasedEpochRandomGenerator;
import com.fasterxml.uuid.impl.TimeBasedReorderedGenerator;
import com.github.f4b6a3.ulid.UlidCreator;
import com.google.common.base.Preconditions;
import com.google.common.io.Resources;
import io.mangoo.constants.Key;
import io.mangoo.constants.Required;
import io.mangoo.core.Application;
import io.mangoo.core.Config;
import io.mangoo.crypto.Argon2Settings;
import io.mangoo.crypto.PasswordHasher;
import io.mangoo.exceptions.MangooHashingException;
import org.apache.commons.codec.binary.Base32;
import org.apache.fory.Fory;
import org.apache.fory.ThreadSafeFory;
import org.apache.fory.config.Language;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.util.Strings;

import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;

public final class CommonUtils {
    private static final Logger LOG = LogManager.getLogger(CommonUtils.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int RANDOM_STRING_MAX_LENGTH = 512;
    private static final int RANDOM_STRING_MIN_LENGTH = 22;
    private static final HexFormat HEX_FORMAT = HexFormat.of();
    private static final Base32 BASE32_ENCODER = new Base32();
    private static final Base64.Encoder BASE64_ENCODER = Base64.getEncoder();
    private static final Base64.Decoder BASE64_DECODER = Base64.getDecoder();
    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder();
    private static final Base64.Encoder BASE64_URL_ENCODER_WITHOUT_PADDING = BASE64_URL_ENCODER.withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();
    private static final TimeBasedReorderedGenerator UUID_V6_GENERATOR = Generators.timeBasedReorderedGenerator();
    private static final TimeBasedEpochRandomGenerator UUID_V7_GENERATOR = Generators.timeBasedEpochRandomGenerator();
    private static final TimeBasedEpochGenerator MONOTONIC_UUID_V7_GENERATOR = Generators.timeBasedEpochGenerator();
    private static final int MAX_BYTE_LENGTH = Integer.MAX_VALUE / Byte.SIZE;
    private static final ThreadSafeFory FORY = Fory.builder()
            .withLanguage(Language.JAVA)
            .requireClassRegistration(true)
            .buildThreadSafeFory();

    private CommonUtils() {
    }

    /**
     * Must be called during application startup before first use; only deserialize data from trusted sources.
     */
    public static void registerSerializable(Class<?> type) {
        Objects.requireNonNull(type, Required.CLASS);
        FORY.register(type);
    }

    /**
     * Returns an Argon2id hash in the PHC string format.
     * Throws {@link MangooHashingException} if no hashing slot becomes available within authentication.hashing.timeout.
     */
    public static String hashArgon2(String cleartext, String salt) {
        Argument.requireNonBlank(cleartext, Required.CLEARTEXT);
        Argument.requireNonBlank(salt, Required.SALT);

        return Application.getInstance(PasswordHasher.class).hash(cleartext, salt);
    }

    /**
     * Returns an Argon2id hash in the PHC string format for the given settings.
     * Does not need a started application. Settings below the accepted minimum are rejected.
     */
    public static String hashArgon2(String cleartext, String salt, Argon2Settings settings) {
        Argument.requireNonBlank(cleartext, Required.CLEARTEXT);
        Argument.requireNonBlank(salt, Required.SALT);
        Objects.requireNonNull(settings, Required.SETTINGS);

        return PasswordHasher.with(settings).hash(cleartext, salt);
    }

    /**
     * Uses the application secret as salt; throws MangooHashingException if no hashing slot becomes available in time.
     */
    public static String hashArgon2(String cleartext) {
        Argument.requireNonBlank(cleartext, Required.CLEARTEXT);

        var salt = Application.getInstance(Config.class).getString(Key.APPLICATION_SECRET);
        return hashArgon2(cleartext, salt);
    }

    /**
     * PHC hashes are verified with their embedded parameters, legacy non-PHC hashes with the former defaults (m=80000, t=6, p=2) and the given salt.
     * Throws {@link MangooHashingException} instead of returning false if no hashing slot becomes available in time.
     */
    public static boolean matchArgon2(String cleartext, String salt, String hash) {
        Argument.requireNonBlank(cleartext, Required.CLEARTEXT);
        Argument.requireNonBlank(salt, Required.SALT);
        Argument.requireNonBlank(hash, Required.HASH);

        return Application.getInstance(PasswordHasher.class).matches(cleartext, salt, hash);
    }

    /**
     * Uses the application secret as salt, otherwise behaves like {@link #matchArgon2(String, String, String)}.
     */
    public static boolean matchArgon2(String cleartext, String hash) {
        Argument.requireNonBlank(cleartext, Required.CLEARTEXT);
        Argument.requireNonBlank(hash, Required.HASH);

        var salt = Application.getInstance(Config.class).getString(Key.APPLICATION_SECRET);

        return matchArgon2(cleartext, salt, hash);
    }

    /**
     * True for legacy non-PHC hashes and for hashes whose parameters differ from the current configuration.
     * Only evaluate after matchArgon2 returned true, as a failed login must never trigger a rehash.
     */
    public static boolean needsRehash(String hash) {
        Argument.requireNonBlank(hash, Required.HASH);

        return Application.getInstance(PasswordHasher.class).needsRehash(hash);
    }

    /**
     * Returns the lowercase hexadecimal SHA3-512 hash of the UTF-8 encoded input.
     *
     * @param data the data to hash
     * @return the hexadecimal hash
     * @throws IllegalStateException if SHA3-512 is unavailable
     */
    public static String hexSHA3_512(String data) {
        Argument.requireNonBlank(data, Required.DATA);

        try {
            var digest = MessageDigest.getInstance("SHA3-512");
            return HEX_FORMAT.formatHex(digest.digest(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA3-512 is not available", e);
        }
    }

    /**
     * Uses SHA3-512; returns null if hashing failed.
     *
     * @deprecated Use {@link #hexSHA3_512(String)} instead.
     */
    @Deprecated
    public static String hexSHA512(String data) {
        try {
            return hexSHA3_512(data);
        } catch (IllegalStateException e) {
            LOG.error("Failed to create hash of data", e);
            return null;
        }
    }

    /**
     * The object's class must be registered via {@link #registerSerializable(Class)} first.
     */
    public static String serializeToBase64(Serializable object)  {
        Objects.requireNonNull(object, Required.OBJECT);

        byte[] serialize = FORY.serialize(object);
        return BASE64_ENCODER.encodeToString(serialize);
    }

    /**
     * Only use with trusted data; the object's class must be registered via {@link #registerSerializable(Class)} first.
     */
    @SuppressWarnings("unchecked")
    public static <T> T deserializeFromBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);

        byte[] bytes = BASE64_DECODER.decode(data);
        return (T) FORY.deserialize(bytes);
    }

    public static byte[] encodeToBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE64_ENCODER.encode(data.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] urlEncodeToBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE64_URL_ENCODER.encode(data.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] urlEncodeWithoutPaddingToBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE64_URL_ENCODER_WITHOUT_PADDING.encode(data.getBytes(StandardCharsets.UTF_8));
    }

    public static String urlEncodeWithoutPaddingToBase64(byte [] data) {
        Objects.requireNonNull(data, Required.DATA);
        return BASE64_URL_ENCODER_WITHOUT_PADDING.encodeToString(data);
    }

    public static byte[] urlDecodeFromBase64(byte[] data) {
        Objects.requireNonNull(data, Required.DATA);
        return BASE64_URL_DECODER.decode(data);
    }

    public static byte[] urlDecodeFromBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE64_URL_DECODER.decode(data.getBytes(StandardCharsets.UTF_8));
    }

    public static String encodeToBase32(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE32_ENCODER.encodeToString(data.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] encodeToBase64(byte[] data) {
        Objects.requireNonNull(data, Required.DATA);
        return BASE64_ENCODER.encode(data);
    }

    public static byte[] decodeFromBase64(String data) {
        Argument.requireNonBlank(data, Required.DATA);
        return BASE64_DECODER.decode(data);
    }


    /**
     * Generates a random UUID version 4.
     *
     * @return the canonical UUID string
     */
    public static String uuidV4() {
        return UUID.randomUUID().toString();
    }

    /**
     * Generates a deterministic UUID version 5 using SHA-1.
     *
     * @param namespace the namespace UUID
     * @param name the name within the namespace
     * @return the canonical UUID string
     */
    public static String uuidV5(final UUID namespace, final String name) {
        Objects.requireNonNull(namespace, Required.NAMESPACE);
        Objects.requireNonNull(name, Required.NAME);

        return Generators.nameBasedGenerator(namespace)
                .generate(name)
                .toString();
    }

    /**
     * Generates a deterministic UUID version 5 using SHA-1.
     *
     * @param namespace the namespace UUID string
     * @param name the name within the namespace
     * @return the canonical UUID string
     */
    public static String uuidV5(final String namespace, final String name) {
        Objects.requireNonNull(namespace, Required.NAMESPACE);

        return uuidV5(UUID.fromString(namespace), name);
    }

    /**
     * Generates a time-ordered UUID version 6.
     *
     * @return the canonical UUID string
     */
    public static String uuidV6() {
        return UUID_V6_GENERATOR.generate().toString();
    }

    /**
     * Generates a time-ordered UUID version 7 with
     * additional per-call randomness.
     *
     * @return the canonical UUID string
     */
    public static String uuidV7() {
        return UUID_V7_GENERATOR.generate().toString();
    }

    /**
     * Generates a UUID version 7 with an incrementing
     * random component within the same millisecond.
     *
     * @return the canonical UUID string
     */
    public static String monotonicUuidV7() {
        return MONOTONIC_UUID_V7_GENERATOR.generate().toString();
    }

    /**
     * Generates a time-ordered ULID.
     *
     * @return the canonical 26-character ULID string
     */
    public static String ulid() {
        return UlidCreator.getUlid().toString();
    }

    /**
     * Generates a monotonic ULID.
     *
     * @return the canonical 26-character ULID string
     */
    public static String monotonicUlid() {
        return UlidCreator.getMonotonicUlid().toString();
    }

    public static int bitLength(byte[] bytes) {
        Objects.requireNonNull(bytes, Required.BYTES);
        return bytes.length <= MAX_BYTE_LENGTH ? bytes.length * Byte.SIZE : 0;
    }

    public static int bitLength(String string) {
        Argument.requireNonBlank(string, Required.STRING);
        return bitLength(string.getBytes(StandardCharsets.UTF_8));
    }

    public static <K, V> Map<K, V> copyMap(Map<K, V> originalMap) {
        Objects.requireNonNull(originalMap, Required.MAP);

        return new HashMap<>(originalMap);
    }

    public static Map<String, String> toStringMap(Map<String, Object> originalMap) {
        Objects.requireNonNull(originalMap, Required.MAP);

        Map<String, String> result = HashMap.newHashMap(originalMap.size());
        originalMap.forEach((key, value) -> result.put(key, Objects.toString(value, null)));
        return result;
    }

    /**
     * Uses SecureRandom and the URL-safe Base64 alphabet.
     */
    public static String randomString(int length) {
        Preconditions.checkArgument(length >= RANDOM_STRING_MIN_LENGTH,
                "Length must be at least %s characters for security", RANDOM_STRING_MIN_LENGTH);
        Preconditions.checkArgument(length <= RANDOM_STRING_MAX_LENGTH,
                "Length must not exceed %s characters", RANDOM_STRING_MAX_LENGTH);

        int bytesNeeded = Math.ceilDiv(length * 6, Byte.SIZE);
        var randomBytes = new byte[bytesNeeded];
        SECURE_RANDOM.nextBytes(randomBytes);

        var token = BASE64_URL_ENCODER_WITHOUT_PADDING.encodeToString(randomBytes);
        return token.substring(0, length);
    }

    public static boolean resourceExists(String name) {
        Argument.requireNonBlank(name, Required.NAME);

        try {
            Resources.getResource(name);
            return true;
        } catch (IllegalArgumentException e) { // NOSONAR Intentionally not logging or throwing this exception
            return false;
        }
    }

    /**
     * Returns an empty string if the resource cannot be read.
     *
     * @throws IllegalArgumentException if the resource does not exist
     */
    public static String readResourceToString(String resource) {
        Argument.requireNonBlank(resource, Required.RESOURCE);

        try {
            return Resources.toString(Resources.getResource(resource), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // An unreadable resource yields an empty string
            return Strings.EMPTY;
        }
    }
}
