package com.haroya.road.find;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

@Configuration(proxyBeanMethods = false)
class AttestConfiguration {
  @Bean
  X509Certificate appAttestRoot() throws CertificateException, IOException {
    var pem = new ClassPathResource("find/Apple_App_Attestation_Root_CA.crt");
    try (var input = pem.getInputStream()) {
      return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
    }
  }

  @Bean
  AttestationVerifier attestationVerifier(
      @Value("${APP_ATTEST_APP_ID:}") String appId,
      @Value("${APP_ATTEST_ENVIRONMENT:}") String environment,
      X509Certificate appAttestRoot)
      throws GeneralSecurityException, IOException {
    if (appId.isEmpty() && environment.isEmpty()) {
      return (keyId, attestation, challenge) -> {
        throw AttestInput.ATTESTATION.invalid();
      };
    }
    return new AppleAttestVerifier(appId, environment, appAttestRoot);
  }
}
