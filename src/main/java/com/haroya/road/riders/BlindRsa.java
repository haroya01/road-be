package com.haroya.road.riders;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;

final class BlindRsa {
  static final int BYTES = 256;
  static final PSSParameterSpec PSS =
      new PSSParameterSpec("SHA-384", "MGF1", MGF1ParameterSpec.SHA384, 48, 1);

  private BlindRsa() {}

  static KeyPair generate() {
    try {
      var generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(new RSAKeyGenParameterSpec(BYTES * 8, RSAKeyGenParameterSpec.F4));
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static RSAPrivateCrtKey privateKey(byte[] encoded) {
    try {
      return (RSAPrivateCrtKey)
          KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(encoded));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static PublicKey publicKey(byte[] encoded) {
    try {
      return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encoded));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean signable(byte[] blinded, BigInteger modulus) {
    var value = new BigInteger(1, blinded);
    return value.compareTo(BigInteger.ONE) > 0 && value.compareTo(modulus) < 0;
  }

  static byte[] sign(RSAPrivateCrtKey key, byte[] blinded) {
    try {
      // SunJCE re-checks the CRT result only in ENCRYPT_MODE; one wrong result reveals the key.
      var cipher = Cipher.getInstance("RSA/ECB/NoPadding", "SunJCE");
      cipher.init(Cipher.ENCRYPT_MODE, key);
      byte[] raw = cipher.doFinal(blinded);
      byte[] signature = new byte[blinded.length];
      System.arraycopy(raw, 0, signature, signature.length - raw.length, raw.length);
      return signature;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean verify(PublicKey key, byte[] message, byte[] signature) {
    try {
      var verifier = Signature.getInstance("RSASSA-PSS");
      verifier.setParameter(PSS);
      verifier.initVerify(key);
      verifier.update(message);
      return verifier.verify(signature);
    } catch (GeneralSecurityException e) {
      return false;
    }
  }
}
