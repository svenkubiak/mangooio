package io.mangoo.crypto;

import io.mangoo.constants.Required;
import io.mangoo.exceptions.MangooEncryptionException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HybridCipherTest {
    private static final String PLAIN_TEXT = "This is a super secret message!";

    private final Crypto crypto = new Crypto();

    @Test
    void testRoundTrip() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);

        String encrypted = crypto.hybridEncrypt(PLAIN_TEXT, publicKey);

        assertNotEquals(PLAIN_TEXT, encrypted);
        assertEquals(PLAIN_TEXT, crypto.hybridDecrypt(encrypted, privateKey));
    }

    @Test
    void testBinaryRoundTrip() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);
        byte[] plain = new byte[] {0, 1, 2, (byte) 0xFF, 'a'};

        byte[] encrypted = crypto.hybridEncrypt(plain, publicKey);

        assertEquals(1, encrypted[0]);
        assertFalse(Arrays.equals(plain, encrypted));
        assertArrayEquals(plain, crypto.hybridDecrypt(encrypted, privateKey));
    }

    @Test
    void testEmptyPlainTextRoundTrip() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);

        assertEquals("", crypto.hybridDecrypt(crypto.hybridEncrypt("", publicKey), privateKey));
    }

    @Test
    void testLargerPlainTextRoundTrip() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);
        byte[] plain = "a".repeat(4096).getBytes(StandardCharsets.UTF_8);

        assertArrayEquals(plain, crypto.hybridDecrypt(crypto.hybridEncrypt(plain, publicKey), privateKey));
    }

    @Test
    void testEncryptionIsNotDeterministic() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);

        String first = crypto.hybridEncrypt(PLAIN_TEXT, publicKey);
        String second = crypto.hybridEncrypt(PLAIN_TEXT, publicKey);

        assertNotEquals(first, second);
        assertEquals(PLAIN_TEXT, crypto.hybridDecrypt(first, privateKey));
        assertEquals(PLAIN_TEXT, crypto.hybridDecrypt(second, privateKey));
    }

    @Test
    void testWrongPrivateKeyIsRejected() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String other = crypto.generateHybridKey();
        String encrypted = crypto.hybridEncrypt(PLAIN_TEXT, crypto.hybridPublicKey(privateKey));

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(encrypted, other));
    }

    @Test
    void testTamperedCiphertextIsRejected() throws Exception {
        String privateKey = crypto.generateHybridKey();
        byte[] encrypted = crypto.hybridEncrypt(PLAIN_TEXT.getBytes(StandardCharsets.UTF_8), crypto.hybridPublicKey(privateKey));
        encrypted[encrypted.length - 1] ^= 0x01;

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(encrypted, privateKey));
    }

    @Test
    void testTamperedVersionIsRejected() throws Exception {
        String privateKey = crypto.generateHybridKey();
        byte[] encrypted = crypto.hybridEncrypt(PLAIN_TEXT.getBytes(StandardCharsets.UTF_8), crypto.hybridPublicKey(privateKey));
        encrypted[0] = 0x02;

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(encrypted, privateKey));
    }

    @Test
    void testTamperedKemCiphertextIsRejected() throws Exception {
        String privateKey = crypto.generateHybridKey();
        byte[] encrypted = crypto.hybridEncrypt(PLAIN_TEXT.getBytes(StandardCharsets.UTF_8), crypto.hybridPublicKey(privateKey));
        encrypted[80] ^= 0x01;

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(encrypted, privateKey));
    }

    @Test
    void testTruncatedCiphertextIsRejected() throws Exception {
        String privateKey = crypto.generateHybridKey();

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(new byte[] {1, 0, 1}, privateKey));
    }

    @Test
    void testPublicKeyStringIsRejectedAsPrivateKey() throws Exception {
        String privateKey = crypto.generateHybridKey();
        String publicKey = crypto.hybridPublicKey(privateKey);
        String encrypted = crypto.hybridEncrypt(PLAIN_TEXT, publicKey);

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridDecrypt(encrypted, publicKey));
    }

    @Test
    void testPrivateKeyStringIsRejectedAsPublicKey() throws Exception {
        String privateKey = crypto.generateHybridKey();

        assertThrows(MangooEncryptionException.class, () -> crypto.hybridEncrypt(PLAIN_TEXT, privateKey));
    }

    @Test
    void testNullPublicKeyIsRejected() {
        var exception = assertThrows(NullPointerException.class, () -> crypto.hybridEncrypt(PLAIN_TEXT, (String) null));

        assertEquals(Required.KEY, exception.getMessage());
    }

    @Test
    void testNullPrivateKeyIsRejected() {
        var exception = assertThrows(NullPointerException.class, () -> crypto.hybridDecrypt(PLAIN_TEXT, (String) null));

        assertEquals(Required.KEY, exception.getMessage());
    }

    @Test
    void testBlankKeyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> crypto.hybridPublicKey(" "));
    }

    @Test
    void testInvalidKeyEncodingIsRejected() {
        assertThrows(MangooEncryptionException.class, () -> crypto.hybridPublicKey("%%%%"));
    }
}
