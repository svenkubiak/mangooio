package io.mangoo.utils;

import io.mangoo.TestExtension;
import io.mangoo.constants.Required;
import io.mangoo.core.Application;
import io.mangoo.core.Config;
import io.mangoo.crypto.Argon2Settings;
import org.apache.fory.Fory;
import org.apache.fory.config.Language;
import org.apache.fory.exception.InsecureException;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ExtendWith({TestExtension.class})
@Execution(ExecutionMode.CONCURRENT)
class CommonUtilsTest {
    private static final UUID DNS_NAMESPACE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");
    private static final int ID_SAMPLE_SIZE = 1_000;

    @BeforeAll
    static void registerSerializableTypes() {
        CommonUtils.registerSerializable(TestSerializableObject.class);
    }

    @Test
    void testHashArgon2WithSaltNullCleartext() {
        //given
        String cleartext = null;
        String salt = "test-salt";

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.hashArgon2(cleartext, salt));
        assertThat(exception.getMessage(), containsString("cleartext can not be null"));
    }

    @Test
    void testHashArgon2WithSaltNullSalt() {
        //given
        String cleartext = "test-password";
        String salt = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.hashArgon2(cleartext, salt));
        assertThat(exception.getMessage(), containsString("salt can not be null"));
    }

    @Test
    void testHashArgon2NullCleartext() {
        //given
        String cleartext = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.hashArgon2(cleartext));
        assertThat(exception.getMessage(), containsString("cleartext can not be null"));
    }

    @Test
    void testHashArgon2IsPhcFormattedWithTheConfiguredParameters() {
        //given
        String cleartext = "test-password";
        String salt = "test-salt";
        var config = Application.getInstance(Config.class);

        //when
        String hash = CommonUtils.hashArgon2(cleartext, salt);

        //then
        assertThat(hash, startsWith("$argon2id$v=19$m=%s,t=%s,p=%s$".formatted(
                config.getAuthenticationHashingMemory(),
                config.getAuthenticationHashingIterations(),
                config.getAuthenticationHashingParallelism())));
        assertThat(hash.split("\\$").length, equalTo(6));
    }

    @Test
    void testFreshHashDoesNotNeedRehash() {
        //given
        String hash = CommonUtils.hashArgon2("test-password", "test-salt");

        //then
        assertThat(CommonUtils.needsRehash(hash), equalTo(false));
    }

    @Test
    void testLegacyHashStillMatchesAndNeedsRehash() {
        //given a bare Base64 hash as earlier mangoo I/O versions stored it
        String cleartext = "test-password";
        String salt = "test-salt";
        String legacy = legacyHash(cleartext, salt);

        //then
        assertThat(CommonUtils.matchArgon2(cleartext, salt, legacy), equalTo(true));
        assertThat(CommonUtils.matchArgon2("wrong-password", salt, legacy), equalTo(false));
        assertThat(CommonUtils.needsRehash(legacy), equalTo(true));
    }

    private static String legacyHash(String cleartext, String salt) {
        return Base64.getEncoder().encodeToString(argon2(cleartext, salt, Argon2Settings.LEGACY));
    }

    private static byte[] argon2(String cleartext, String salt, Argon2Settings settings) {
        var parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withParallelism(settings.parallelism())
                .withMemoryAsKB(settings.memoryKb())
                .withSalt(salt.getBytes(StandardCharsets.UTF_8))
                .withIterations(settings.iterations())
                .build();

        var generator = new Argon2BytesGenerator();
        generator.init(parameters);

        var hash = new byte[32];
        generator.generateBytes(cleartext.getBytes(StandardCharsets.UTF_8), hash);

        return hash;
    }

    @Test
    void testMatchArgon2WithSalt() {
        //given
        String cleartext = "test-password";
        String salt = "test-salt";
        String hash = CommonUtils.hashArgon2(cleartext, salt);

        //when
        boolean match = CommonUtils.matchArgon2(cleartext, salt, hash);

        //then
        assertThat(match, equalTo(true));
    }

    @Test
    void testMatchArgon2WithSaltWrongSaltForALegacyHash() {
        //given a legacy hash has no salt of its own, the given one is used
        String cleartext = "test-password";
        String salt = "test-salt";
        String wrongSalt = "wrong-salt";
        String hash = legacyHash(cleartext, salt);

        //when
        boolean match = CommonUtils.matchArgon2(cleartext, wrongSalt, hash);

        //then
        assertThat(match, equalTo(false));
    }

    @Test
    void testMatchArgon2WithSaltNullCleartext() {
        //given
        String cleartext = null;
        String salt = "test-salt";
        String hash = "test-hash";

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.matchArgon2(cleartext, salt, hash));
        assertThat(exception.getMessage(), containsString("cleartext can not be null"));
    }

    @Test
    void testMatchArgon2WithSaltNullSalt() {
        //given
        String cleartext = "test-password";
        String salt = null;
        String hash = "test-hash";

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.matchArgon2(cleartext, salt, hash));
        assertThat(exception.getMessage(), containsString("salt can not be null"));
    }

    @Test
    void testMatchArgon2WithSaltNullHash() {
        //given
        String cleartext = "test-password";
        String salt = "test-salt";
        String hash = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.matchArgon2(cleartext, salt, hash));
        assertThat(exception.getMessage(), containsString("hash can not be null"));
    }

    @Test
    void testMatchArgon2NullCleartext() {
        //given
        String cleartext = null;
        String hash = "test-hash";

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.matchArgon2(cleartext, hash));
        assertThat(exception.getMessage(), containsString("cleartext can not be null"));
    }

    @Test
    void testMatchArgon2NullHash() {
        //given
        String cleartext = "test-password";
        String hash = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.matchArgon2(cleartext, hash));
        assertThat(exception.getMessage(), containsString("hash can not be null"));
    }

    @Test
    void testHexSHA512() {
        //given
        String data = "test-data";

        //when
        String hash = CommonUtils.hexSHA512(data);

        //then SHA3-512 of the UTF-8 bytes as lowercase hex
        assertThat(hash, equalTo("5196a85e2963e0006fde0f5e289172239e7ba456a311a5066a4a4335e5dabfb0"
                + "8faac91ca3ba50a0b9605ee07b39558303ec7a976a3157d6bfd66ecd25c755e9"));
    }

    @Test
    void testHexSHA512NullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.hexSHA512(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testHexSHA3_512() {
        //given
        String data = "test-data";

        //when
        String hash = CommonUtils.hexSHA3_512(data);

        //then
        assertThat(hash, equalTo("5196a85e2963e0006fde0f5e289172239e7ba456a311a5066a4a4335e5dabfb0"
                + "8faac91ca3ba50a0b9605ee07b39558303ec7a976a3157d6bfd66ecd25c755e9"));
    }

    @Test
    void testHexSHA3_512NullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.hexSHA3_512(data));
        assertThat(exception.getMessage(), containsString(Required.DATA));
    }

    @Test
    void testSerializeToBase64NullObject() {
        //given
        Serializable object = null;

        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.serializeToBase64(object));
        assertThat(exception.getMessage(), containsString("object can not be null"));
    }

    @Test
    void testDeserializeFromBase64() {
        //given
        TestSerializableObject originalObject = new TestSerializableObject("test-value", 123);
        String serialized = CommonUtils.serializeToBase64(originalObject);

        //when
        TestSerializableObject deserializedObject = CommonUtils.deserializeFromBase64(serialized);

        //then
        assertThat(deserializedObject, not(nullValue()));
        assertThat(deserializedObject.getValue(), equalTo(originalObject.getValue()));
        assertThat(deserializedObject.getNumber(), equalTo(originalObject.getNumber()));
    }

    @Test
    void testDeserializeFromBase64DoesNotInstantiateUnregisteredClass() {
        //given
        Fory fory = Fory.builder()
                .withLanguage(Language.JAVA)
                .requireClassRegistration(false)
                .build();
        String data = Base64.getEncoder().encodeToString(fory.serialize(new UnregisteredObject("payload")));

        //when
        Object deserialized = CommonUtils.deserializeFromBase64(data);

        //then
        assertThat(deserialized, not(instanceOf(UnregisteredObject.class)));
    }

    @Test
    void testSerializeToBase64RejectsUnregisteredClass() {
        //when & then
        assertThrows(InsecureException.class, () -> CommonUtils.serializeToBase64(new UnregisteredObject("payload")));
    }

    @Test
    void testDeserializeFromBase64NullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.deserializeFromBase64(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testEncodeToBase64String() {
        //given
        String data = "test-data";

        //when
        byte[] encoded = CommonUtils.encodeToBase64(data);

        //then
        assertThat(new String(encoded, StandardCharsets.UTF_8), equalTo("dGVzdC1kYXRh"));
    }

    @Test
    void testEncodeToBase64StringNullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.encodeToBase64(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testEncodeToBase32() {
        //given
        String data = "test-data";

        //when
        String encoded = CommonUtils.encodeToBase32(data);

        //then
        assertThat(encoded, equalTo("ORSXG5BNMRQXIYI="));
    }

    @Test
    void testEncodeToBase32NullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.encodeToBase32(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testEncodeToBase64ByteArray() {
        //given
        byte[] data = "test-data".getBytes(StandardCharsets.UTF_8);

        //when
        byte[] encoded = CommonUtils.encodeToBase64(data);

        //then
        assertThat(new String(encoded, StandardCharsets.UTF_8), equalTo("dGVzdC1kYXRh"));
    }

    @Test
    void testEncodeToBase64ByteArrayNullData() {
        //given
        byte[] data = null;

        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.encodeToBase64(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testDecodeFromBase64() {
        //given
        String originalData = "test-data";
        byte[] encoded = CommonUtils.encodeToBase64(originalData);
        String encodedString = new String(encoded);

        //when
        byte[] decoded = CommonUtils.decodeFromBase64(encodedString);

        //then
        assertThat(new String(decoded), equalTo(originalData));
    }

    @Test
    void testDecodeFromBase64NullData() {
        //given
        String data = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.decodeFromBase64(data));
        assertThat(exception.getMessage(), containsString("data can not be null"));
    }

    @Test
    void testUuidV4() {
        //when
        String uuid = CommonUtils.uuidV4();

        //then
        assertCanonicalUuid(uuid, 4);
        assertUniqueIdentifiers(CommonUtils::uuidV4, value -> assertCanonicalUuid(value, 4));
    }

    @Test
    void testUuidV5WithUuidNamespace() {
        //given
        UUID namespace = DNS_NAMESPACE;
        String name = "www.example.com";

        //when
        String uuid = CommonUtils.uuidV5(namespace, name);

        //then - RFC 9562, Appendix A.4
        assertCanonicalUuid(uuid, 5);
        assertThat(uuid, equalTo("2ed6657d-e927-568b-95e1-2665a8aea6a2"));
    }

    @Test
    void testUuidV5WithStringNamespace() {
        //given
        String namespace = DNS_NAMESPACE.toString();
        String name = "www.example.com";

        //when
        String uuid = CommonUtils.uuidV5(namespace, name);

        //then
        assertCanonicalUuid(uuid, 5);
        assertThat(uuid, equalTo("2ed6657d-e927-568b-95e1-2665a8aea6a2"));
    }

    @Test
    void testUuidV5IsDeterministic() {
        //given
        String name = "customer-4711";
        String expected = CommonUtils.uuidV5(DNS_NAMESPACE, name);

        //when
        var identifiers = IntStream.range(0, ID_SAMPLE_SIZE)
                .parallel()
                .mapToObj(index -> CommonUtils.uuidV5(DNS_NAMESPACE, name))
                .toList();

        //then
        assertThat(identifiers, everyItem(equalTo(expected)));
        assertThat(CommonUtils.uuidV5(DNS_NAMESPACE.toString(), name), equalTo(expected));
    }

    @Test
    void testUuidV5WithDifferentNames() {
        //when
        String first = CommonUtils.uuidV5(DNS_NAMESPACE, "customer-4711");
        String second = CommonUtils.uuidV5(DNS_NAMESPACE, "customer-4712");

        //then
        assertThat(first, not(equalTo(second)));
    }

    @Test
    void testUuidV5WithDifferentNamespaces() {
        //given
        UUID urlNamespace = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8");
        String name = "example.com";

        //when
        String first = CommonUtils.uuidV5(DNS_NAMESPACE, name);
        String second = CommonUtils.uuidV5(urlNamespace, name);

        //then
        assertThat(first, not(equalTo(second)));
    }

    @Test
    void testUuidV5WithUnicodeName() {
        //given
        String name = "caf\u00e9";

        //when
        String uuid = CommonUtils.uuidV5(DNS_NAMESPACE, name);

        //then - independently calculated using UTF-8
        assertThat(uuid, equalTo("5e2e2331-a683-5e18-b56d-666e31574b41"));
    }

    @Test
    void testUuidV5WithEmptyName() {
        //when
        String uuid = CommonUtils.uuidV5(DNS_NAMESPACE, "");

        //then
        assertCanonicalUuid(uuid, 5);
        assertThat(uuid, equalTo("4ebd0208-8328-5d69-8c44-ec50939c0967"));
    }

    @Test
    void testUuidV5WithNullUuidNamespace() {
        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.uuidV5((UUID) null, "example.com"));
        assertThat(exception.getMessage(), equalTo(Required.NAMESPACE));
    }

    @Test
    void testUuidV5WithNullStringNamespace() {
        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.uuidV5((String) null, "example.com"));
        assertThat(exception.getMessage(), equalTo(Required.NAMESPACE));
    }

    @Test
    void testUuidV5WithNullName() {
        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.uuidV5(DNS_NAMESPACE, null));
        assertThat(exception.getMessage(), equalTo(Required.NAME));
    }

    @Test
    void testUuidV5WithStringNamespaceAndNullName() {
        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.uuidV5(DNS_NAMESPACE.toString(), null));
        assertThat(exception.getMessage(), equalTo(Required.NAME));
    }

    @Test
    void testUuidV5WithInvalidNamespace() {
        //when & then
        assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.uuidV5("invalid-uuid", "example.com"));
    }

    @Test
    void testUuidV6() {
        //when
        String uuid = CommonUtils.uuidV6();

        //then
        assertCanonicalUuid(uuid, 6);
        assertUniqueIdentifiers(CommonUtils::uuidV6, value -> assertCanonicalUuid(value, 6));
    }

    @Test
    void testUuidV7() {
        //when
        String uuid = CommonUtils.uuidV7();

        //then
        assertCanonicalUuid(uuid, 7);
        assertUniqueIdentifiers(CommonUtils::uuidV7, value -> assertCanonicalUuid(value, 7));
    }

    @Test
    @ResourceLock("CommonUtils.monotonicUuidV7")
    void testMonotonicUuidV7() {
        //when
        String uuid = CommonUtils.monotonicUuidV7();

        //then
        assertCanonicalUuid(uuid, 7);
        assertUniqueIdentifiers(CommonUtils::monotonicUuidV7, value -> assertCanonicalUuid(value, 7));
    }

    @Test
    @ResourceLock("CommonUtils.monotonicUuidV7")
    void testMonotonicUuidV7IsMonotonicWithinSameMillisecond() {
        //when & then
        assertMonotonicIdentifiers(CommonUtils::monotonicUuidV7, 13);
    }

    @Test
    void testUlid() {
        //when
        String ulid = CommonUtils.ulid();

        //then
        assertCanonicalUlid(ulid);
        assertUniqueIdentifiers(CommonUtils::ulid, CommonUtilsTest::assertCanonicalUlid);
    }

    @Test
    @ResourceLock("CommonUtils.monotonicUlid")
    void testMonotonicUlid() {
        //when
        String ulid = CommonUtils.monotonicUlid();

        //then
        assertCanonicalUlid(ulid);
        assertUniqueIdentifiers(CommonUtils::monotonicUlid, CommonUtilsTest::assertCanonicalUlid);
    }

    @Test
    @ResourceLock("CommonUtils.monotonicUlid")
    void testMonotonicUlidIsMonotonicWithinSameMillisecond() {
        //when & then
        assertMonotonicIdentifiers(CommonUtils::monotonicUlid, 10);
    }

    private static void assertCanonicalUuid(String value, int version) {
        assertThat(value, notNullValue());
        assertThat(value.length(), equalTo(36));

        UUID uuid = UUID.fromString(value);
        assertThat(uuid.toString(), equalTo(value));
        assertThat(uuid.version(), equalTo(version));
        assertThat(uuid.variant(), equalTo(2));
    }

    private static void assertCanonicalUlid(String value) {
        assertThat(value, notNullValue());
        assertThat(value.length(), equalTo(26));
        assertThat(value, matchesPattern("[0-7][0-9A-HJKMNP-TV-Z]{25}"));
    }

    private static void assertUniqueIdentifiers(Supplier<String> generator, Consumer<String> validator) {
        // Generate identifiers concurrently; verify their format and uniqueness afterwards.
        var identifiers = IntStream.range(0, ID_SAMPLE_SIZE)
                .parallel()
                .mapToObj(index -> generator.get())
                .toList();

        identifiers.forEach(validator);
        assertThat(identifiers.stream().distinct().count(), equalTo((long) ID_SAMPLE_SIZE));
    }

    private static void assertMonotonicIdentifiers(Supplier<String> generator, int timestampPrefixLength) {
        String previous = generator.get();
        int sameTimestampPairs = 0;

        // Compare sequential calls sharing an encoded timestamp. Do not assume the wall clock never moves backwards.
        for (int index = 1; index < ID_SAMPLE_SIZE; index++) {
            String current = generator.get();
            String previousTimestamp = previous.substring(0, timestampPrefixLength);
            String currentTimestamp = current.substring(0, timestampPrefixLength);

            if (previousTimestamp.equals(currentTimestamp)) {
                assertThat(current, greaterThan(previous));
                sameTimestampPairs++;
            }

            previous = current;
        }

        // A very slow or heavily loaded runner may produce no same-millisecond pairs.
        assumeTrue(sameTimestampPairs > 0, "No consecutive identifiers share an encoded timestamp");
    }

    @Test
    void testBitLengthByteArray() {
        //given
        byte[] bytes = "test".getBytes();

        //when
        int bitLength = CommonUtils.bitLength(bytes);

        //then
        assertThat(bitLength, equalTo(bytes.length * 8));
    }

    @Test
    void testBitLengthByteArrayNull() {
        //given
        byte[] bytes = null;

        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.bitLength(bytes));
        assertThat(exception.getMessage(), containsString("bytes can not be null"));
    }

    @Test
    void testBitLengthByteArrayEmpty() {
        //given
        byte[] bytes = new byte[0];

        //when
        int bitLength = CommonUtils.bitLength(bytes);

        //then
        assertThat(bitLength, equalTo(0));
    }

    @Test
    void testBitLengthByteArrayLarge() {
        //given
        byte[] bytes = new byte[Integer.MAX_VALUE / 8 + 1];

        //when
        int bitLength = CommonUtils.bitLength(bytes);

        //then
        assertThat(bitLength, equalTo(0));
    }

    @Test
    void testBitLengthString() {
        //given
        String string = "test";

        //when
        int bitLength = CommonUtils.bitLength(string);

        //then
        assertThat(bitLength, equalTo(string.getBytes().length * 8));
    }

    @Test
    void testBitLengthStringNull() {
        //given
        String string = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.bitLength(string));
        assertThat(exception.getMessage(), containsString("string can not be null"));
    }

    @Test
    void testCopyMap() {
        //given
        Map<String, String> originalMap = new HashMap<>();
        originalMap.put("key1", "value1");

        //when
        Map<String, String> copiedMap = CommonUtils.copyMap(originalMap);
        copiedMap.put("key2", "value2");

        //then
        assertThat(copiedMap.get("key1"), equalTo("value1"));
        assertThat(originalMap.containsKey("key2"), equalTo(false));
    }

    @Test
    void testCopyMapNull() {
        //given
        Map<String, String> originalMap = null;

        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.copyMap(originalMap));
        assertThat(exception.getMessage(), containsString("map can not be null"));
    }

    @Test
    void testToStringMap() {
        //given
        Map<String, Object> originalMap = new HashMap<>();
        originalMap.put("string", "value");
        originalMap.put("integer", 123);
        originalMap.put("null", null);

        //when
        Map<String, String> stringMap = CommonUtils.toStringMap(originalMap);

        //then
        assertThat(stringMap, not(sameInstance(originalMap)));
        assertThat(stringMap.get("string"), equalTo("value"));
        assertThat(stringMap.get("integer"), equalTo("123"));
        assertThat(stringMap.get("null"), nullValue());
    }

    @Test
    void testToStringMapNull() {
        //given
        Map<String, Object> originalMap = null;

        //when & then
        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> CommonUtils.toStringMap(originalMap));
        assertThat(exception.getMessage(), containsString("map can not be null"));
    }

    @Test
    void testToStringMapEmpty() {
        //given
        Map<String, Object> originalMap = new HashMap<>();

        //when
        Map<String, String> stringMap = CommonUtils.toStringMap(originalMap);

        //then
        assertThat(stringMap, not(sameInstance(originalMap)));
        assertThat(stringMap.size(), equalTo(0));
    }

    @Test
    void testRandomString() {
        //given
        int length = 30;

        //when
        String randomString = CommonUtils.randomString(length);

        //then
        assertThat(randomString.length(), equalTo(length));
    }

    @Test
    void testRandomStringMinimumLength() {
        //given
        int length = 22; // MIN_LENGTH

        //when
        String randomString = CommonUtils.randomString(length);

        //then
        assertThat(randomString.length(), equalTo(length));
    }

    @Test
    void testRandomStringMaximumLength() {
        //given
        int length = 512; // MAX_LENGTH

        //when
        String randomString = CommonUtils.randomString(length);

        //then
        assertThat(randomString.length(), equalTo(length));
    }

    @Test
    void testRandomStringTooShort() {
        //given
        int length = 21; // Less than MIN_LENGTH

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.randomString(length));
        assertThat(exception.getMessage(), containsString("Length must be at least 22 characters for security"));
    }

    @Test
    void testRandomStringTooLong() {
        //given
        int length = 513; // Greater than MAX_LENGTH

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.randomString(length));
        assertThat(exception.getMessage(), containsString("Length must not exceed 512 characters"));
    }

    @Test
    void testResourceExists() {
        //given
        String resourceName = "version.properties"; // Known to exist in the project

        //when
        boolean exists = CommonUtils.resourceExists(resourceName);

        //then
        assertThat(exists, equalTo(true));
    }

    @Test
    void testResourceExistsNonExistent() {
        //given
        String resourceName = "non-existent-resource.txt";

        //when
        boolean exists = CommonUtils.resourceExists(resourceName);

        //then
        assertThat(exists, equalTo(false));
    }

    @Test
    void testResourceExistsNull() {
        //given
        String resourceName = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.resourceExists(resourceName));
        assertThat(exception.getMessage(), containsString("name can not be null"));
    }

    @Test
    void testReadResourceToString() {
        //given
        String resource = "version.properties"; // Known to exist in the project

        //when
        String content = CommonUtils.readResourceToString(resource);

        //then
        assertThat(content, not(nullValue()));
        assertThat(content, not(emptyString()));
    }

    @Test
    void testReadResourceToStringNonExistent() {
        //given
        String resource = "non-existent-resource.txt";

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.readResourceToString(resource));
        assertThat(exception.getMessage(), containsString("resource non-existent-resource.txt not found."));
    }

    @Test
    void testReadResourceToStringNull() {
        //given
        String resource = null;

        //when & then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CommonUtils.readResourceToString(resource));
        assertThat(exception.getMessage(), containsString("resource can not be null"));
    }

    private record UnregisteredObject(String value) implements Serializable {
    }

    private static class TestSerializableObject implements Serializable {
        private static final long serialVersionUID = 1L;
        private final String value;
        private final int number;

        public TestSerializableObject(String value, int number) {
            this.value = value;
            this.number = number;
        }

        public String getValue() {
            return value;
        }

        public int getNumber() {
            return number;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            TestSerializableObject that = (TestSerializableObject) o;
            return number == that.number && Objects.equals(value, that.value);
        }

        @Override
        public int hashCode() {
            return Objects.hash(value, number);
        }
    }
}