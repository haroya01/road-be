package com.haroya.road.find;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import tools.jackson.dataformat.cbor.CBORMapper;

final class SyntheticAttestation {
  static final String APP = "TEST000000.example.test";
  static final String DEVELOPMENT = "appattestdevelop";
  static final String PRODUCTION = "appattest\0\0\0\0\0\0\0";
  private static final CBORMapper CBOR = new CBORMapper();
  private static final HexFormat HEX = HexFormat.of();
  private final KeyPair issuer = pair();
  final X509Certificate root;
  private final X509Certificate intermediate;

  SyntheticAttestation() throws Exception {
    var ca = pair();
    root = certificate("root", ca, "root", ca, null);
    intermediate = certificate("issuer", issuer, "root", ca, null);
  }

  static KeyPair pair() throws Exception {
    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    return generator.generateKeyPair();
  }

  private static X509Certificate certificate(
      String subject, KeyPair key, String parent, KeyPair signer, byte[] nonce) throws Exception {
    var now = Instant.now();
    var builder =
        new JcaX509v3CertificateBuilder(
            new X500Name("CN=" + parent),
            BigInteger.valueOf(System.nanoTime()).abs(),
            Date.from(now.minusSeconds(3600)),
            Date.from(now.plusSeconds(3600)),
            new X500Name("CN=" + subject),
            key.getPublic());
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(nonce == null));
    if (nonce != null)
      builder.addExtension(
          new ASN1ObjectIdentifier("1.2.840.113635.100.8.2"),
          false,
          new DERSequence(new DERTaggedObject(true, 1, new DEROctetString(nonce))));
    return new JcaX509CertificateConverter()
        .getCertificate(
            builder.build(
                new JcaContentSignerBuilder("SHA256withECDSA").build(signer.getPrivate())));
  }

  static byte[] hash(byte[] bytes) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(bytes);
  }

  static String encode(byte[] bytes) {
    return Base64.getEncoder().encodeToString(bytes);
  }

  static byte[] point(KeyPair key) {
    return SubjectPublicKeyInfo.getInstance(key.getPublic().getEncoded())
        .getPublicKeyData()
        .getBytes();
  }

  enum Fault {
    NONE,
    WRONG_APP,
    PRODUCTION,
    COUNTER,
    CREDENTIAL_ID,
    KEY_HASH,
    COSE_KEY,
    NONCE,
    SIGNATURE,
    MISSING_ISSUER
  }

  Map<String, String> request(KeyPair device, byte[] challenge, Fault fault) throws Exception {
    byte[] point = point(device);
    byte[] id = hash(point);
    if (fault == Fault.KEY_HASH) id[0] ^= 1;
    var credential = id.clone();
    if (fault == Fault.CREDENTIAL_ID) credential[0] ^= 1;
    byte[] cose = fault == Fault.COSE_KEY ? point(pair()) : point;
    String app = fault == Fault.WRONG_APP ? APP + ".other" : APP;
    String aaguid = fault == Fault.PRODUCTION ? PRODUCTION : DEVELOPMENT;
    byte[] extensions =
        fault == Fault.PRODUCTION
            ? CBOR.writeValueAsBytes(
                Map.of("apple_validation_category_01", 2, "apple_bundle_version_01", "1"))
            : new byte[0];
    var auth =
        ByteBuffer.allocate(164 + extensions.length)
            .put(hash(app.getBytes(UTF_8)))
            .put((byte) (extensions.length == 0 ? 0x41 : 0xc1))
            .putInt(fault == Fault.COUNTER ? 1 : 0)
            .put(aaguid.getBytes(UTF_8))
            .putShort((short) credential.length)
            .put(credential)
            .put(HEX.parseHex("a5010203262001215820"))
            .put(cose, 1, 32)
            .put(HEX.parseHex("225820"))
            .put(cose, 33, 32)
            .put(extensions)
            .array();
    var nonce = hash(ByteBuffer.allocate(auth.length + 32).put(auth).put(hash(challenge)).array());
    if (fault == Fault.NONCE) nonce[0] ^= 1;
    byte[] leaf =
        certificate("device", device, "issuer", fault == Fault.SIGNATURE ? pair() : issuer, nonce)
            .getEncoded();
    var chain =
        fault == Fault.MISSING_ISSUER ? List.of(leaf) : List.of(leaf, intermediate.getEncoded());
    var statement = Map.of("x5c", chain, "receipt", new byte[] {1});
    var object =
        CBOR.writeValueAsBytes(
            Map.of("fmt", "apple-appattest", "attStmt", statement, "authData", auth));
    return Map.of(
        "keyId", encode(id), "challenge", encode(challenge), "attestation", encode(object));
  }

  static byte[] assertion(
      KeyPair device, String app, int flags, int count, byte[] tail, byte[] payload)
      throws Exception {
    byte[] auth =
        ByteBuffer.allocate(37 + tail.length)
            .put(hash(app.getBytes(UTF_8)))
            .put((byte) flags)
            .putInt(count)
            .put(tail)
            .array();
    var signer = Signature.getInstance("SHA256withECDSA");
    signer.initSign(device.getPrivate());
    signer.update(hash(ByteBuffer.allocate(auth.length + 32).put(auth).put(hash(payload)).array()));
    return CBOR.writeValueAsBytes(Map.of("signature", signer.sign(), "authenticatorData", auth));
  }

  static byte[] extensions() {
    return CBOR.writeValueAsBytes(
        Map.of("apple_validation_category_01", 2, "apple_bundle_version_01", "41"));
  }
}
