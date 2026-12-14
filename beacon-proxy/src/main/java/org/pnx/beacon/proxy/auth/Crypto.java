package org.pnx.beacon.proxy.auth;

import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwa.AlgorithmConstraints;
import org.jose4j.json.JsonUtil;
import org.jose4j.jwx.HeaderParameterNames;
import org.jose4j.lang.JoseException;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

/**
 * Cryptography of the Bedrock login: ES384 JWTs, ECDH key agreement and the AES stream cipher.
 * <p>
 * Self-contained on purpose: the protocol library's {@code EncryptionUtils} downloads Xbox Live metadata
 * in its static initialiser, so merely touching it fails when Microsoft's services are unreachable.
 */
public final class Crypto {

    public static final String JWT_ALGORITHM = AlgorithmIdentifiers.ECDSA_USING_P384_CURVE_AND_SHA384;
    static final AlgorithmConstraints ES384_ONLY =
            new AlgorithmConstraints(AlgorithmConstraints.ConstraintType.PERMIT, JWT_ALGORITHM);

    /** Key Mojang signs the legacy Xbox Live certificate chain with. */
    public static final ECPublicKey MOJANG_ROOT_KEY;
    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        try {
            MOJANG_ROOT_KEY = parsePublicKey("MHYwEAYHKoZIzj0CAQYFK4EEACIDYgAECRXueJeTDqNRRgJi/vlRufByu/2G0i2Ebt6YMar5QX/"
                    + "R0DIIyrJMcUpruK4QveTfJSTp3Shlq4Gk34cD/4GUWwkv0DVuzeuB+tXija7HBxii03NHDbPAD0AKnLr2wdAp");
        } catch (GeneralSecurityException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Crypto() {
    }

    public static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp384r1"), RANDOM);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("secp384r1 keys are unavailable on this JVM", e);
        }
    }

    public static ECPublicKey parsePublicKey(String base64) throws GeneralSecurityException {
        try {
            return (ECPublicKey) KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (IllegalArgumentException | ClassCastException e) {
            throw new GeneralSecurityException("invalid EC public key", e);
        }
    }

    public static String encodePublicKey(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static byte[] randomSalt() {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return salt;
    }

    /** Session key: SHA-256(salt || ECDH(local, remote)). */
    public static SecretKey deriveKey(PrivateKey local, PublicKey remote, byte[] salt) throws GeneralSecurityException {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(local);
        agreement.doPhase(remote, true);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(salt);
        digest.update(agreement.generateSecret());
        return new SecretKeySpec(digest.digest(), "AES");
    }

    /** AES-256-CTR (CFB8 before protocol 428) as the game uses it. */
    public static Cipher createCipher(boolean ctr, boolean encrypt, SecretKey key) {
        try {
            byte[] iv;
            String transformation;
            if (ctr) {
                iv = new byte[16];
                System.arraycopy(key.getEncoded(), 0, iv, 0, 12);
                iv[15] = 2;
                transformation = "AES/CTR/NoPadding";
            } else {
                iv = Arrays.copyOf(key.getEncoded(), 16);
                transformation = "AES/CFB8/NoPadding";
            }
            Cipher cipher = Cipher.getInstance(transformation);
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
            return cipher;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES is unavailable on this JVM", e);
        }
    }

    /** Signs {@code claims} as an ES384 JWT whose {@code x5u} header carries the signer's public key. */
    public static String sign(KeyPair keyPair, Map<String, ?> claims) {
        return sign(keyPair, encodePublicKey(keyPair.getPublic()), claims);
    }

    /** {@link #sign(KeyPair, Map)} with the public key already encoded, for a key that signs often. */
    public static String sign(KeyPair keyPair, String encodedPublicKey, Map<String, ?> claims) {
        try {
            JsonWebSignature jws = new JsonWebSignature();
            jws.setAlgorithmHeaderValue(JWT_ALGORITHM);
            jws.setHeader(HeaderParameterNames.X509_URL, encodedPublicKey);
            jws.setPayload(JsonUtil.toJson(claims));
            jws.setKey(keyPair.getPrivate());
            return jws.getCompactSerialization();
        } catch (JoseException e) {
            throw new IllegalStateException("Cannot sign JWT", e);
        }
    }

    public static String createHandshakeJwt(KeyPair keyPair, byte[] salt) {
        return sign(keyPair, Map.of("salt", Base64.getEncoder().encodeToString(salt)));
    }

    /** Public key and salt a server sent in its {@code ServerToClientHandshakePacket}. */
    public record Handshake(PublicKey serverKey, byte[] salt) {
    }

    public static Handshake readHandshakeJwt(String jwt) throws GeneralSecurityException {
        try {
            JsonWebSignature jws = new JsonWebSignature();
            jws.setCompactSerialization(jwt);
            jws.setAlgorithmConstraints(ES384_ONLY);
            ECPublicKey serverKey = parsePublicKey(jws.getHeader(HeaderParameterNames.X509_URL));
            jws.setKey(serverKey);
            if (!jws.verifySignature()) {
                throw new GeneralSecurityException("handshake signature does not match its key");
            }
            Object salt = JsonUtil.parseJson(jws.getPayload()).get("salt");
            if (!(salt instanceof String saltString)) {
                throw new GeneralSecurityException("handshake has no salt");
            }
            return new Handshake(serverKey, Base64.getDecoder().decode(saltString));
        } catch (JoseException | IllegalArgumentException e) {
            throw new GeneralSecurityException("invalid handshake JWT: " + e.getMessage(), e);
        }
    }
}
