package com.haroya.road.admin;

import static com.haroya.road.admin.AdminSession.Purpose.*;
import static com.haroya.road.admin.Operator.NAME;
import static com.haroya.road.admin.Operator.require;

import com.haroya.road.admin.AdminSession.Challenge;
import com.haroya.road.admin.AdminSession.Purpose;
import com.webauthn4j.converter.AuthenticatorDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.attestation.AttestationObject;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.webauthn.api.*;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationProvider;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationRequestToken;
import org.springframework.security.web.webauthn.jackson.WebauthnJacksonModule;
import org.springframework.security.web.webauthn.management.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class Passkeys {
  static final JsonMapper JSON =
      JsonMapper.builder()
          .addModule(new WebauthnJacksonModule())
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final Duration TIMEOUT = Duration.ofSeconds(90);
  private static final ObjectConverter CONVERTER = new ObjectConverter();
  private final OperatorKeys keys;
  private final Webauthn4JRelyingPartyOperations rp;
  private final Operator operator;
  private final boolean internal;
  private final String origin;

  Passkeys(String host, Operator operator, OperatorKeys keys, boolean internal) {
    this.keys = keys;
    this.operator = operator;
    this.internal = internal;
    origin = "https://" + host + (internal ? ":8443" : "");
    var entity = PublicKeyCredentialRpEntity.builder().id(host).name("Road").build();
    rp = new Webauthn4JRelyingPartyOperations(operator, keys, entity, Set.of(origin));
    rp.setCustomizeCreationOptions(
        options ->
            options
                .timeout(TIMEOUT)
                .authenticatorSelection(
                    AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.REQUIRED)
                        .userVerification(UserVerificationRequirement.REQUIRED)
                        .build()));
    rp.setCustomizeRequestOptions(
        options -> options.timeout(TIMEOUT).userVerification(UserVerificationRequirement.REQUIRED));
  }

  Object options(Purpose purpose) {
    if (purpose == REGISTER) {
      var principal =
          UsernamePasswordAuthenticationToken.authenticated(
              NAME, null, List.of(new SimpleGrantedAuthority("ENROLL")));
      return rp.createPublicKeyCredentialCreationOptions(() -> principal);
    }
    return rp.createCredentialRequestOptions(() -> null);
  }

  private void check(PublicKeyCredential<?> credential) {
    require(
        PublicKeyCredentialType.PUBLIC_KEY.equals(credential.getType())
            && credential.getRawId().toBase64UrlString().equals(credential.getId()));
    require(
        credential.getRawId().getBytes().length > 0
            && credential.getRawId().getBytes().length <= 1023);
    var data = JSON.readTree(credential.getResponse().getClientDataJSON().getBytes());
    require(
        origin.equals(data.path("origin").asString())
            && !data.path("crossOrigin").asBoolean(false)
            && !data.has("topOrigin"));
  }

  void register(Challenge challenge, byte[] input) {
    PublicKeyCredential<AuthenticatorAttestationResponse> credential =
        JSON.readValue(input, new TypeReference<>() {});
    check(credential);
    var object =
        CONVERTER
            .getCborConverter()
            .readValue(
                credential.getResponse().getAttestationObject().getBytes(),
                AttestationObject.class);
    require(
        Arrays.equals(
            object.getAuthenticatorData().getAttestedCredentialData().getCredentialId(),
            credential.getRawId().getBytes()));
    rp.registerCredential(
        new ImmutableRelyingPartyRegistrationRequest(
            (PublicKeyCredentialCreationOptions) challenge.options(),
            new RelyingPartyPublicKey(credential, NAME)));
  }

  Authentication authenticate(Challenge challenge, byte[] input) {
    PublicKeyCredential<AuthenticatorAssertionResponse> credential =
        JSON.readValue(input, new TypeReference<>() {});
    check(credential);
    require(operator.findById(credential.getResponse().getUserHandle()) != null);
    var request =
        new RelyingPartyAuthenticationRequest(
            (PublicKeyCredentialRequestOptions) challenge.options(), credential);
    var provider =
        new WebAuthnAuthenticationProvider(
            rp,
            name -> {
              require(NAME.equals(name) && (internal || operator.active()));
              return User.withUsername(name)
                  .password("")
                  .roles(internal ? "ENROLL" : "ADMIN")
                  .build();
            });
    var result = provider.authenticate(new WebAuthnAuthenticationRequestToken(request));
    var data =
        new AuthenticatorDataConverter(CONVERTER)
            .convert(credential.getResponse().getAuthenticatorData().getBytes());
    keys.backupState(data.isFlagBS());
    return result;
  }
}
