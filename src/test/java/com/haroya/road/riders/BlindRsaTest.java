package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.fixture.BlindTickets;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.HexFormat;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class BlindRsaTest {
  private static final int WIDTH = BlindRsa.BYTES;

  private static Properties vector() throws Exception {
    var vector = new Properties();
    try (var in =
        BlindRsaTest.class.getResourceAsStream("/rfc9474/a3-pss-deterministic.properties")) {
      vector.load(in);
    }
    return vector;
  }

  @Test
  void matchesTheDeterministicVectorOfRfc9474AppendixA3() throws Exception {
    var vector = vector();
    java.util.function.Function<String, byte[]> bytes =
        name -> HexFormat.of().parseHex(vector.getProperty(name));
    java.util.function.Function<String, BigInteger> number =
        name -> new BigInteger(1, bytes.apply(name));
    BigInteger n = number.apply("n"), e = number.apply("e"), d = number.apply("d");
    BigInteger p = number.apply("p"), q = number.apply("q"), one = BigInteger.ONE;
    var factory = KeyFactory.getInstance("RSA");
    var open = (RSAPublicKey) factory.generatePublic(new RSAPublicKeySpec(n, e));
    var secret =
        (RSAPrivateCrtKey)
            factory.generatePrivate(
                new RSAPrivateCrtKeySpec(
                    n,
                    e,
                    d,
                    p,
                    q,
                    d.mod(p.subtract(one)),
                    d.mod(q.subtract(one)),
                    q.modInverse(p)));
    byte[] message = bytes.apply("msg");
    byte[] encoded = BlindTickets.encode(open, message, bytes.apply("salt"));
    assertThat(encoded).isEqualTo(bytes.apply("encoded_msg"));
    byte[] blinded = BlindTickets.blind(open, encoded, number.apply("inv"));
    assertThat(blinded).isEqualTo(bytes.apply("blinded_msg"));
    byte[] signed = BlindRsa.sign(secret, blinded);
    assertThat(signed).isEqualTo(bytes.apply("blind_sig"));
    byte[] signature = BlindTickets.unblind(open, signed, number.apply("inv"));
    assertThat(signature).isEqualTo(bytes.apply("sig"));
    assertThat(BlindRsa.verify(open, message, signature)).isTrue();
    message[0] ^= 1;
    assertThat(BlindRsa.verify(open, message, signature)).isFalse();
  }

  @Test
  void generatedKeysSurviveStorageAndSignWhatThePhoneBlinded() throws Exception {
    var pair = BlindRsa.generate();
    var open = (RSAPublicKey) BlindRsa.publicKey(pair.getPublic().getEncoded());
    var secret = BlindRsa.privateKey(pair.getPrivate().getEncoded());
    assertThat(open.getModulus().bitLength()).isEqualTo(2048);
    assertThat(open.getPublicExponent()).isEqualTo(65537);
    var blinded = BlindTickets.blind(open);
    byte[] signature =
        BlindTickets.unblind(open, BlindRsa.sign(secret, blinded.value()), blinded.inverse());
    assertThat(BlindRsa.verify(open, blinded.message(), signature)).isTrue();
    assertThat(BlindRsa.verify(open, blinded.message(), new byte[255])).isFalse();
    assertThat(BlindRsa.verify(open, blinded.message(), blinded.value())).isFalse();
    var other = BlindRsa.publicKey(BlindRsa.generate().getPublic().getEncoded());
    assertThat(BlindRsa.verify(other, blinded.message(), signature)).isFalse();
  }

  @Test
  void aSignatureStartingWithZerosKeepsItsLength() throws Exception {
    var pair = BlindTickets.pair();
    var open = (RSAPublicKey) pair.getPublic();
    byte[] expected = new byte[WIDTH];
    expected[WIDTH - 1] = 7;
    byte[] blinded = new byte[WIDTH];
    byte[] raw =
        BigInteger.valueOf(7).modPow(open.getPublicExponent(), open.getModulus()).toByteArray();
    int size = Math.min(raw.length, WIDTH);
    System.arraycopy(raw, raw.length - size, blinded, WIDTH - size, size);
    assertThat(BlindRsa.sign(BlindRsa.privateKey(pair.getPrivate().getEncoded()), blinded))
        .isEqualTo(expected);
  }

  @Test
  void refusesValuesThatWouldComeBackUnblindedOrOutOfRange() {
    var n = BigInteger.ONE.shiftLeft(2047).add(BigInteger.ONE);
    assertThat(BlindRsa.signable(new byte[WIDTH], n)).isFalse();
    byte[] one = new byte[WIDTH];
    one[WIDTH - 1] = 1;
    assertThat(BlindRsa.signable(one, n)).isFalse();
    one[WIDTH - 1] = 2;
    assertThat(BlindRsa.signable(one, n)).isTrue();
    byte[] modulus = new byte[WIDTH];
    modulus[0] = (byte) 0x80;
    assertThat(BlindRsa.signable(modulus, n)).isTrue();
    modulus[WIDTH - 1] = 1;
    assertThat(BlindRsa.signable(modulus, n)).isFalse();
  }
}
