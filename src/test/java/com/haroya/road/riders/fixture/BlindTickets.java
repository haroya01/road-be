package com.haroya.road.riders.fixture;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.util.Base64;
import org.springframework.jdbc.core.JdbcTemplate;

public final class BlindTickets {
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int HASH = 48, SALT = 48;

  public record Blinded(byte[] message, byte[] value, BigInteger inverse) {}

  private BlindTickets() {}

  public static KeyPair pair() throws GeneralSecurityException {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    return generator.generateKeyPair();
  }

  public static void insert(JdbcTemplate jdbc, String id, LocalDate signsFrom, KeyPair pair) {
    jdbc.update(
        "insert into observed_keys values(?,?,?,?)",
        id,
        signsFrom,
        pair.getPublic().getEncoded(),
        pair.getPrivate().getEncoded());
  }

  public static byte[] random(int bytes) {
    byte[] value = new byte[bytes];
    RANDOM.nextBytes(value);
    return value;
  }

  public static Blinded blind(RSAPublicKey key) throws GeneralSecurityException {
    byte[] message = random(32);
    BigInteger inverse;
    do {
      inverse = new BigInteger(key.getModulus().bitLength() - 1, RANDOM);
    } while (!inverse.gcd(key.getModulus()).equals(BigInteger.ONE));
    return new Blinded(message, blind(key, encode(key, message, random(SALT)), inverse), inverse);
  }

  public static byte[] blind(RSAPublicKey key, byte[] encoded, BigInteger inverse) {
    var n = key.getModulus();
    var factor = inverse.modInverse(n).modPow(key.getPublicExponent(), n);
    return bytes(new BigInteger(1, encoded).multiply(factor).mod(n), length(key));
  }

  public static byte[] unblind(RSAPublicKey key, byte[] signed, BigInteger inverse) {
    return bytes(new BigInteger(1, signed).multiply(inverse).mod(key.getModulus()), length(key));
  }

  public static byte[] encode(RSAPublicKey key, byte[] message, byte[] salt)
      throws GeneralSecurityException {
    int bits = key.getModulus().bitLength() - 1, length = (bits + 7) / 8;
    byte[] hash =
        sha384(
            ByteBuffer.allocate(8 + HASH + SALT)
                .put(8, sha384(message))
                .put(8 + HASH, salt)
                .array());
    byte[] data = new byte[length - HASH - 1];
    data[data.length - SALT - 1] = 1;
    System.arraycopy(salt, 0, data, data.length - SALT, SALT);
    for (int i = 0; i * HASH < data.length; i++) {
      byte[] mask = sha384(ByteBuffer.allocate(HASH + 4).put(hash).putInt(i).array());
      for (int j = 0; j < HASH && i * HASH + j < data.length; j++) data[i * HASH + j] ^= mask[j];
    }
    data[0] &= (byte) (0xff >> (8 * length - bits));
    return ByteBuffer.allocate(length).put(data).put(hash).put((byte) 0xbc).array();
  }

  public static String header(byte[] message, byte[] signature, String keyId) {
    var encoder = Base64.getUrlEncoder().withoutPadding();
    return encoder.encodeToString(message) + "." + encoder.encodeToString(signature) + "." + keyId;
  }

  private static byte[] sha384(byte[] value) throws GeneralSecurityException {
    return MessageDigest.getInstance("SHA-384").digest(value);
  }

  private static int length(RSAPublicKey key) {
    return (key.getModulus().bitLength() + 7) / 8;
  }

  private static byte[] bytes(BigInteger value, int length) {
    byte[] raw = value.toByteArray();
    byte[] padded = new byte[length];
    int size = Math.min(raw.length, length);
    System.arraycopy(raw, raw.length - size, padded, length - size, size);
    return padded;
  }
}
