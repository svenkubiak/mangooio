package io.mangoo.crypto;

import com.google.common.base.Preconditions;
import io.mangoo.constants.Required;
import io.mangoo.exceptions.MangooEncryptionException;
import io.mangoo.utils.CommonUtils;
import org.apache.commons.lang3.RegExUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KDF;
import javax.crypto.KEM;
import javax.crypto.KeyAgreement;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.HKDFParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.DestroyFailedException;
import javax.security.auth.Destroyable;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AsymmetricKey;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Objects;

public class Crypto {
    private static final Logger LOG = LogManager.getLogger(Crypto.class);
    private static final String TRANSFORMATION = "RSA/None/OAEPWITHSHA-512ANDMGF1PADDING";
    private static final String ALGORITHM = "RSA";
    private static final String AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KEY_DERIVATION_ALGORITHM = "SHA-256";
    private static final int KEY_LENGTH = 3072;
    private static final int MIN_KEY_LENGTH = 32;
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_LENGTH = 16;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final String SUN_JCE = "SunJCE";
    private static final String SUN_EC = "SunEC";
    private static final String X25519 = "X25519";
    private static final String ML_KEM_768 = "ML-KEM-768";
    private static final String HKDF_SHA256 = "HKDF-SHA256";
    private static final byte[] HYBRID_INFO_LABEL = "mangooio-hybrid-v1".getBytes(StandardCharsets.US_ASCII);
    private static final int HYBRID_KEY_VERSION = 1;
    private static final int HYBRID_MESSAGE_VERSION = 1;
    private static final int HYBRID_PUBLIC = 1;
    private static final int HYBRID_PRIVATE = 2;
    private static final int HYBRID_AES_KEY_LENGTH = 32;
    private static final int HYBRID_SHARED_SECRET_LENGTH = 32;
    private static final int ML_KEM_CIPHERTEXT_LENGTH = 1088;
    private static final int MAX_X25519_ENCODING = 256;
    private static final int MAX_ML_KEM_ENCODING = 8192;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();


    public Crypto() {
        Security.addProvider(new BouncyCastleProvider());
    }

    /** Expects the IV prepended to the ciphertext; returns null if decryption fails, e.g. because the ciphertext was tampered with. */
    public String decrypt(String encryptedText, String key) {
        Objects.requireNonNull(encryptedText, Required.ENCRYPTED_TEXT);
        Objects.requireNonNull(key, Required.KEY);

        try {
            byte[] combined = CommonUtils.decodeFromBase64(encryptedText);
            if (combined.length <= GCM_IV_LENGTH) {
                throw new IllegalArgumentException("Invalid encrypted payload");
            }

            var iv = new byte[GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);

            var cipherText = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherText.length);

            var cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(key), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));

            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            LOG.error("Failed to decrypt data", e);
        }

        return null;
    }

    /** Uses AES-256-GCM with a random IV prepended to the ciphertext; returns null if encryption fails. */
    public String encrypt(String plainText, String key) {
        Objects.requireNonNull(plainText, Required.PLAIN_TEXT);
        Objects.requireNonNull(key, Required.KEY);

        try {
            var iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);

            var cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(key), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            var combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);

            return new String(CommonUtils.encodeToBase64(combined), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            LOG.error("Failed to encrypt data", e);
        }

        return null;
    }

    // Hashes the full ASCII secret with SHA-256 instead of truncating it, so all of its entropy contributes to the key.
    private SecretKey deriveKey(String secret) {
        Objects.requireNonNull(secret, Required.SECRET);

        String sanitized = RegExUtils.replaceAll(secret, "[^\\x00-\\x7F]", "");
        Preconditions.checkArgument(sanitized.length() >= MIN_KEY_LENGTH,
                "Encryption key must be at least " + MIN_KEY_LENGTH + " characters");

        try {
            var digest = MessageDigest.getInstance(KEY_DERIVATION_ALGORITHM);
            byte[] keyBytes = digest.digest(sanitized.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to derive encryption key", e);
        }
    }

    /**
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #generateHybridKey()} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public KeyPair generateKeyPair() {
        KeyPair keyPair = null;
        try {
            var keyPairGenerator = KeyPairGenerator.getInstance(ALGORITHM);
            keyPairGenerator.initialize(KEY_LENGTH, new SecureRandom());
            keyPair = keyPairGenerator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            LOG.error("Failed to create public/private key pair", e);
        }

        return keyPair;
    }

    /**
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #hybridEncrypt(byte[], String)} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public byte[] encrypt(byte[] text, PublicKey key) throws MangooEncryptionException {
        Objects.requireNonNull(text, Required.PLAIN_TEXT);
        Objects.requireNonNull(key, Required.PUBLIC_KEY);

        byte[] encrypt = null;
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            encrypt = cipher.doFinal(text);
        } catch (NoSuchAlgorithmException | NoSuchPaddingException | IllegalBlockSizeException | BadPaddingException | InvalidKeyException e) {
            throw new MangooEncryptionException("Failed to encrypt clear text with public key", e);
        }

        return encrypt;
    }

    /**
     * Returns the ciphertext Base64 encoded.
     *
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #hybridEncrypt(String, String)} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public String encrypt(String text, PublicKey key) throws MangooEncryptionException {
        Objects.requireNonNull(text, Required.PLAIN_TEXT);
        Objects.requireNonNull(key, Required.PUBLIC_KEY);

        var encrypt = "";
        try {
            byte[] cipherText = encrypt(text.getBytes(StandardCharsets.UTF_8), key);
            encrypt = new String(CommonUtils.encodeToBase64(cipherText), StandardCharsets.UTF_8);
        } catch (MangooEncryptionException e) {
            throw new MangooEncryptionException("Failed to encrypt clear text with public key", e);
        }

        return encrypt;
    }

    /**
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #hybridDecrypt(byte[], String)} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public byte[] decrypt(byte[] text, PrivateKey key) throws MangooEncryptionException {
        Objects.requireNonNull(text, Required.ENCRYPTED_TEXT);
        Objects.requireNonNull(key, Required.PRIVATE_KEY);

        byte[] decrypt = null;
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key);
            decrypt = cipher.doFinal(text);
        } catch (InvalidKeyException | NoSuchAlgorithmException | NoSuchPaddingException | IllegalBlockSizeException | BadPaddingException e) {
            throw new MangooEncryptionException("Failed to decrypt encrypted text with private key", e);
        }

        return decrypt;
    }

    /**
     * Expects the ciphertext Base64 encoded.
     *
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #hybridDecrypt(String, String)} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public String decrypt(String text, PrivateKey key) throws MangooEncryptionException {
        Objects.requireNonNull(text, Required.ENCRYPTED_TEXT);
        Objects.requireNonNull(key, Required.PRIVATE_KEY);

        var decrypt = "";
        try {
            byte[] decryptText = decrypt(CommonUtils.decodeFromBase64(text), key);
            decrypt = new String(decryptText, StandardCharsets.UTF_8);
        } catch (MangooEncryptionException e) {
            throw new MangooEncryptionException("Failed to decrypt encrypted text with private key", e);
        }

        return decrypt;
    }

    public String getKeyAsString(Key key) {
        Objects.requireNonNull(key, Required.KEY);

        return new String(CommonUtils.encodeToBase64(key.getEncoded()), StandardCharsets.UTF_8);
    }

    /**
     * Expects a Base64 encoded PKCS#8 key.
     *
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #generateHybridKey()} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public PrivateKey getPrivateKeyFromString(String key) throws MangooEncryptionException {
        Objects.requireNonNull(key, Required.KEY);

        try {
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(CommonUtils.decodeFromBase64(key)));
        } catch (InvalidKeySpecException | NoSuchAlgorithmException e) {
            throw new MangooEncryptionException("Failed to get private key from string", e);
        }
    }

    /**
     * Expects a Base64 encoded X.509 key.
     *
     * @deprecated RSA-3072 is not safe against a cryptographically relevant quantum computer. Use {@link #hybridPublicKey(String)} instead. Removed in version 12.
     */
    @Deprecated(since = "11.2.2", forRemoval = true)
    public PublicKey getPublicKeyFromString(String key) throws MangooEncryptionException {
        Objects.requireNonNull(key, Required.KEY);

        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(CommonUtils.decodeFromBase64(key)));
        } catch (InvalidKeySpecException | NoSuchAlgorithmException e) {
            throw new MangooEncryptionException("Failed to get public key from string", e);
        }
    }

    /** Creates an X25519 and ML-KEM-768 private key. The result is Base64 and contains the public key. */
    public String generateHybridKey() throws MangooEncryptionException {
        return new String(CommonUtils.encodeToBase64(hybridGenerate()), StandardCharsets.UTF_8);
    }

    /** Returns the Base64 public key contained in a hybrid private key from {@link #generateHybridKey()}. */
    public String hybridPublicKey(String privateKey) throws MangooEncryptionException {
        byte[][] parts = readHybridPrivate(decodeHybridKey(privateKey, "Invalid hybrid private key"));
        try {
            return new String(CommonUtils.encodeToBase64(encodeKey(HYBRID_PUBLIC, parts[2], parts[3])), StandardCharsets.UTF_8);
        } finally {
            wipe(parts[0]);
            wipe(parts[1]);
        }
    }

    /** Encrypts with an ephemeral X25519 exchange, ML-KEM-768 and AES-256-GCM. The result is Base64. */
    public String hybridEncrypt(String plainText, String publicKey) throws MangooEncryptionException {
        Objects.requireNonNull(plainText, Required.PLAIN_TEXT);
        return new String(CommonUtils.encodeToBase64(hybridEncrypt(plainText.getBytes(StandardCharsets.UTF_8), publicKey)), StandardCharsets.UTF_8);
    }

    /** Encrypts with an ephemeral X25519 exchange, ML-KEM-768 and AES-256-GCM. */
    public byte[] hybridEncrypt(byte[] plainText, String publicKey) throws MangooEncryptionException {
        Objects.requireNonNull(plainText, Required.PLAIN_TEXT);
        return hybridEncrypt(plainText, decodeHybridKey(publicKey, "Invalid hybrid public key"));
    }

    /** Expects the ciphertext produced by {@link #hybridEncrypt(String, String)}. */
    public String hybridDecrypt(String encryptedText, String privateKey) throws MangooEncryptionException {
        Objects.requireNonNull(encryptedText, Required.ENCRYPTED_TEXT);
        Objects.requireNonNull(privateKey, Required.KEY);
        try {
            return new String(hybridDecrypt(CommonUtils.decodeFromBase64(encryptedText), privateKey), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new MangooEncryptionException("Failed to decrypt with hybrid private key", e);
        }
    }

    /** Expects the ciphertext produced by {@link #hybridEncrypt(byte[], String)}. */
    public byte[] hybridDecrypt(byte[] encryptedText, String privateKey) throws MangooEncryptionException {
        Objects.requireNonNull(encryptedText, Required.ENCRYPTED_TEXT);
        return hybridDecrypt(encryptedText, decodeHybridKey(privateKey, "Invalid hybrid private key"));
    }

    private static byte[] decodeHybridKey(String key, String message) throws MangooEncryptionException {
        Objects.requireNonNull(key, Required.KEY);
        if (key.isBlank()) {
            throw new IllegalArgumentException(Required.KEY);
        }
        try {
            return CommonUtils.decodeFromBase64(key);
        } catch (IllegalArgumentException e) {
            throw new MangooEncryptionException(message, e);
        }
    }

    // X25519 and ML-KEM-768 are combined so a later break of one of them does not reveal the message.
    // HKDF-SHA-256 takes both shared secrets. AES-256-GCM encrypts the plaintext.
    // The KDF info and the GCM additional data bind the ephemeral public key, the ML-KEM ciphertext and the recipient public key.
    // SunEC and SunJCE are named because this class registers BouncyCastle, and an unnamed lookup could select it.
    private static byte[] hybridGenerate() throws MangooEncryptionException {
        byte[] xPrivate = null;
        byte[] kemPrivate = null;
        try {
            var x25519 = KeyPairGenerator.getInstance(X25519, SUN_EC).generateKeyPair();
            var mlKem = KeyPairGenerator.getInstance(ML_KEM_768, SUN_JCE).generateKeyPair();
            byte[] xPublic = encoded(x25519.getPublic());
            xPrivate = encoded(x25519.getPrivate());
            byte[] kemPublic = encoded(mlKem.getPublic());
            kemPrivate = encoded(mlKem.getPrivate());
            readX25519Public(xPublic);
            readX25519Private(xPrivate);
            readMlKemPublic(kemPublic);
            readMlKemPrivate(kemPrivate);
            return encodeKey(HYBRID_PRIVATE, xPrivate, kemPrivate, xPublic, kemPublic);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new MangooEncryptionException("Failed to generate hybrid key pair", e);
        } finally {
            wipe(xPrivate);
            wipe(kemPrivate);
        }
    }

    /** X25519 public encoding, then ML-KEM public encoding. */
    private static byte[][] readHybridPublic(byte[] encoded) throws MangooEncryptionException {
        try {
            var buffer = ByteBuffer.wrap(encoded);
            requireVersion(buffer, HYBRID_KEY_VERSION);
            requireKind(buffer, HYBRID_PUBLIC);
            byte[] x25519 = readChunk(buffer, MAX_X25519_ENCODING);
            byte[] mlKem = readChunk(buffer, MAX_ML_KEM_ENCODING);
            requireExhausted(buffer);
            readX25519Public(x25519);
            readMlKemPublic(mlKem);
            return new byte[][] {x25519, mlKem};
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new MangooEncryptionException("Invalid hybrid public key", e);
        }
    }

    /** X25519 private, ML-KEM private, X25519 public, ML-KEM public. The caller wipes the private encodings. */
    private static byte[][] readHybridPrivate(byte[] encoded) throws MangooEncryptionException {
        byte[] xPrivate = null;
        byte[] kemPrivate = null;
        try {
            var buffer = ByteBuffer.wrap(encoded);
            requireVersion(buffer, HYBRID_KEY_VERSION);
            requireKind(buffer, HYBRID_PRIVATE);
            xPrivate = readChunk(buffer, MAX_X25519_ENCODING);
            kemPrivate = readChunk(buffer, MAX_ML_KEM_ENCODING);
            byte[] xPublic = readChunk(buffer, MAX_X25519_ENCODING);
            byte[] mlKemPublic = readChunk(buffer, MAX_ML_KEM_ENCODING);
            requireExhausted(buffer);
            readX25519Private(xPrivate);
            readMlKemPrivate(kemPrivate);
            readX25519Public(xPublic);
            readMlKemPublic(mlKemPublic);
            return new byte[][] {xPrivate, kemPrivate, xPublic, mlKemPublic};
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            wipe(xPrivate);
            wipe(kemPrivate);
            throw new MangooEncryptionException("Invalid hybrid private key", e);
        }
    }

    private static byte[] hybridEncrypt(byte[] plainText, byte[] publicKey) throws MangooEncryptionException {
        byte[] kemSecretBytes = null;
        byte[] x25519Secret = null;
        byte[] aesKey = null;
        SecretKey kemSecret = null;
        PrivateKey ephemeralPrivate = null;
        try {
            byte[][] parts = readHybridPublic(publicKey);
            byte[] recipientX25519 = parts[0];
            byte[] recipientMlKem = parts[1];
            var xPublic = readX25519Public(recipientX25519);
            var kemPublic = readMlKemPublic(recipientMlKem);

            var ephemeral = KeyPairGenerator.getInstance(X25519, SUN_EC).generateKeyPair();
            ephemeralPrivate = ephemeral.getPrivate();
            byte[] ephemeralPublic = encoded(ephemeral.getPublic());

            var encapsulator = KEM.getInstance(ML_KEM_768, SUN_JCE).newEncapsulator(kemPublic, SECURE_RANDOM);
            requireKemSizes(encapsulator.secretSize(), encapsulator.encapsulationSize());
            var encapsulated = encapsulator.encapsulate(0, encapsulator.secretSize(), "AES");
            kemSecret = encapsulated.key();
            byte[] kemCiphertext = encapsulated.encapsulation();
            if (kemCiphertext == null || kemCiphertext.length != ML_KEM_CIPHERTEXT_LENGTH) {
                throw new IllegalArgumentException("Unexpected ML-KEM ciphertext length");
            }
            kemSecretBytes = copySecret(kemSecret);
            x25519Secret = agree(ephemeralPrivate, xPublic);
            aesKey = derive(kemSecretBytes, x25519Secret, ephemeralPublic, recipientX25519, kemCiphertext, recipientMlKem);

            var iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);
            byte[] header = header(ephemeralPublic, kemCiphertext);
            byte[] ciphertext = gcm(Cipher.ENCRYPT_MODE, aesKey, iv, header, plainText);
            return concat(header, iv, ciphertext);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new MangooEncryptionException("Failed to encrypt with hybrid public key", e);
        } finally {
            wipe(kemSecretBytes);
            wipe(x25519Secret);
            wipe(aesKey);
            destroy(kemSecret);
            destroy(ephemeralPrivate);
        }
    }

    private static byte[] hybridDecrypt(byte[] encryptedText, byte[] privateKey) throws MangooEncryptionException {
        byte[] xPrivateBytes = null;
        byte[] kemPrivateBytes = null;
        byte[] kemSecretBytes = null;
        byte[] x25519Secret = null;
        byte[] aesKey = null;
        SecretKey kemSecret = null;
        PrivateKey xPrivate = null;
        PrivateKey kemPrivate = null;
        try {
            byte[][] parts = readHybridPrivate(privateKey);
            xPrivateBytes = parts[0];
            kemPrivateBytes = parts[1];
            byte[] recipientX25519 = parts[2];
            byte[] recipientMlKem = parts[3];
            var message = message(encryptedText);
            xPrivate = readX25519Private(xPrivateBytes);
            kemPrivate = readMlKemPrivate(kemPrivateBytes);
            var ephemeralPublic = readX25519Public(message.ephemeralPublic());

            var decapsulator = KEM.getInstance(ML_KEM_768, SUN_JCE).newDecapsulator(kemPrivate);
            requireKemSizes(decapsulator.secretSize(), decapsulator.encapsulationSize());
            if (message.kemCiphertext().length != decapsulator.encapsulationSize()) {
                throw new IllegalArgumentException("Unexpected ML-KEM ciphertext length");
            }
            kemSecret = decapsulator.decapsulate(message.kemCiphertext(), 0, decapsulator.secretSize(), "AES");
            kemSecretBytes = copySecret(kemSecret);
            x25519Secret = agree(xPrivate, ephemeralPublic);
            aesKey = derive(kemSecretBytes, x25519Secret, message.ephemeralPublic(), recipientX25519, message.kemCiphertext(), recipientMlKem);
            return gcm(Cipher.DECRYPT_MODE, aesKey, message.iv(), message.header(), message.ciphertext());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new MangooEncryptionException("Failed to decrypt with hybrid private key", e);
        } finally {
            wipe(xPrivateBytes);
            wipe(kemPrivateBytes);
            wipe(kemSecretBytes);
            wipe(x25519Secret);
            wipe(aesKey);
            destroy(kemSecret);
            destroy(xPrivate);
            destroy(kemPrivate);
        }
    }

    private static byte[] agree(PrivateKey privateKey, PublicKey publicKey) throws GeneralSecurityException {
        var agreement = KeyAgreement.getInstance(X25519, SUN_EC);
        agreement.init(privateKey);
        agreement.doPhase(publicKey, true);
        byte[] secret = agreement.generateSecret();
        if (secret.length != HYBRID_SHARED_SECRET_LENGTH || allZero(secret)) {
            wipe(secret);
            throw new IllegalArgumentException("X25519 shared secret was rejected");
        }
        return secret;
    }

    private static byte[] derive(byte[] kemSecret, byte[] x25519Secret, byte[] ephemeralPublic, byte[] recipientX25519,
                                  byte[] kemCiphertext, byte[] recipientMlKem) throws GeneralSecurityException {
        byte[] ikm = concat(kemSecret, x25519Secret);
        try {
            var kdf = KDF.getInstance(HKDF_SHA256, SUN_JCE);
            return kdf.deriveData(HKDFParameterSpec.ofExtract()
                    .addIKM(ikm)
                    .thenExpand(info(ephemeralPublic, recipientX25519, kemCiphertext, recipientMlKem), HYBRID_AES_KEY_LENGTH));
        } finally {
            wipe(ikm);
        }
    }

    private static byte[] info(byte[] ephemeralPublic, byte[] recipientX25519, byte[] kemCiphertext, byte[] recipientMlKem) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(HYBRID_INFO_LABEL);
        writeChunk(out, ephemeralPublic);
        writeChunk(out, recipientX25519);
        writeChunk(out, kemCiphertext);
        writeChunk(out, recipientMlKem);
        return out.toByteArray();
    }

    private static byte[] gcm(int mode, byte[] aesKey, byte[] iv, byte[] aad, byte[] content) throws GeneralSecurityException {
        var cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION, SUN_JCE);
        cipher.init(mode, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
        cipher.updateAAD(aad);
        return cipher.doFinal(content);
    }

    private static byte[] header(byte[] ephemeralPublic, byte[] kemCiphertext) {
        var out = new ByteArrayOutputStream(1 + 2 + ephemeralPublic.length + 2 + kemCiphertext.length);
        out.write(HYBRID_MESSAGE_VERSION);
        writeChunk(out, ephemeralPublic);
        writeChunk(out, kemCiphertext);
        return out.toByteArray();
    }

    private static Message message(byte[] payload) {
        var buffer = ByteBuffer.wrap(payload);
        requireVersion(buffer, HYBRID_MESSAGE_VERSION);
        byte[] ephemeralPublic = readChunk(buffer, MAX_X25519_ENCODING);
        byte[] kemCiphertext = readChunk(buffer, ML_KEM_CIPHERTEXT_LENGTH);
        if (kemCiphertext.length != ML_KEM_CIPHERTEXT_LENGTH) {
            throw new IllegalArgumentException("Unexpected ML-KEM ciphertext length");
        }
        if (buffer.remaining() < GCM_IV_LENGTH + GCM_TAG_LENGTH) {
            throw new IllegalArgumentException("Invalid hybrid ciphertext");
        }
        int headerLength = buffer.position();
        var iv = new byte[GCM_IV_LENGTH];
        buffer.get(iv);
        var ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);
        return new Message(Arrays.copyOf(payload, headerLength), ephemeralPublic, kemCiphertext, iv, ciphertext);
    }

    private static byte[] encodeKey(int kind, byte[]... chunks) {
        try {
            var out = new ByteArrayOutputStream();
            out.write(HYBRID_KEY_VERSION);
            out.write(kind);
            for (byte[] chunk : chunks) {
                writeChunk(out, chunk);
            }
            return out.toByteArray();
        } finally {
            for (byte[] chunk : chunks) {
                wipe(chunk);
            }
        }
    }

    private static void writeChunk(ByteArrayOutputStream out, byte[] chunk) {
        if (chunk.length > 0xFFFF) {
            throw new IllegalArgumentException("Chunk exceeds 65535 bytes");
        }
        out.write(chunk.length >> 8);
        out.write(chunk.length);
        out.writeBytes(chunk);
    }

    private static byte[] readChunk(ByteBuffer buffer, int max) {
        if (buffer.remaining() < 2) {
            throw new IllegalArgumentException("Invalid hybrid payload");
        }
        int length = Short.toUnsignedInt(buffer.getShort());
        if (length == 0 || length > max || buffer.remaining() < length) {
            throw new IllegalArgumentException("Invalid hybrid payload");
        }
        var chunk = new byte[length];
        buffer.get(chunk);
        return chunk;
    }

    private static void requireVersion(ByteBuffer buffer, int expected) {
        if (!buffer.hasRemaining() || (buffer.get() & 0xFF) != expected) {
            throw new IllegalArgumentException("Unexpected version");
        }
    }

    private static void requireKind(ByteBuffer buffer, int expected) {
        if (!buffer.hasRemaining() || (buffer.get() & 0xFF) != expected) {
            throw new IllegalArgumentException("Unexpected key kind");
        }
    }

    private static void requireExhausted(ByteBuffer buffer) {
        if (buffer.hasRemaining()) {
            throw new IllegalArgumentException("Trailing bytes");
        }
    }

    private static void requireKemSizes(int secretSize, int encapsulationSize) {
        if (secretSize != HYBRID_SHARED_SECRET_LENGTH || encapsulationSize != ML_KEM_CIPHERTEXT_LENGTH) {
            throw new IllegalArgumentException("Unexpected ML-KEM-768 sizes");
        }
    }

    private static PublicKey readX25519Public(byte[] encoded) throws GeneralSecurityException {
        var key = KeyFactory.getInstance(X25519, SUN_EC).generatePublic(new X509EncodedKeySpec(encoded));
        requireParameter(key, NamedParameterSpec.X25519);
        return key;
    }

    private static PrivateKey readX25519Private(byte[] encoded) throws GeneralSecurityException {
        var key = KeyFactory.getInstance(X25519, SUN_EC).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        requireParameter(key, NamedParameterSpec.X25519);
        return key;
    }

    private static PublicKey readMlKemPublic(byte[] encoded) throws GeneralSecurityException {
        var key = KeyFactory.getInstance(ML_KEM_768, SUN_JCE).generatePublic(new X509EncodedKeySpec(encoded));
        requireParameter(key, NamedParameterSpec.ML_KEM_768);
        return key;
    }

    private static PrivateKey readMlKemPrivate(byte[] encoded) throws GeneralSecurityException {
        var key = KeyFactory.getInstance(ML_KEM_768, SUN_JCE).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        requireParameter(key, NamedParameterSpec.ML_KEM_768);
        return key;
    }

    private static void requireParameter(Key key, NamedParameterSpec expected) {
        if (key instanceof AsymmetricKey asymmetric
                && asymmetric.getParams() instanceof NamedParameterSpec named
                && expected.getName().equals(named.getName())) {
            return;
        }
        throw new IllegalArgumentException("Unexpected key parameters");
    }

    private static byte[] encoded(Key key) {
        byte[] value = key.getEncoded();
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("Key has no encoding");
        }
        return value.clone();
    }

    private static byte[] copySecret(SecretKey key) {
        byte[] value = key.getEncoded();
        if (value == null || value.length != HYBRID_SHARED_SECRET_LENGTH) {
            throw new IllegalArgumentException("Unexpected shared secret");
        }
        byte[] copy = value.clone();
        wipe(value);
        return copy;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        var out = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static boolean allZero(byte[] value) {
        return MessageDigest.isEqual(value, new byte[value.length]);
    }

    private static void wipe(byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }

    private static void destroy(Object key) {
        if (key instanceof Destroyable destroyable && !destroyable.isDestroyed()) {
            try {
                destroyable.destroy();
            } catch (DestroyFailedException e) {
                // The local copies of the shared secrets are wiped by the caller.
            }
        }
    }

    private record Message(byte[] header, byte[] ephemeralPublic, byte[] kemCiphertext, byte[] iv, byte[] ciphertext) {
    }
}
