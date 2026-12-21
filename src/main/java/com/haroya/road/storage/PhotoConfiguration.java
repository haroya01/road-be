package com.haroya.road.storage;

import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.validation.annotation.Validated;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PhotoConfiguration.Settings.class)
class PhotoConfiguration {
  @Validated
  @ConfigurationProperties("photos")
  record Settings(@NotBlank String bucket, @NotBlank String region) {}

  private static final URI LOCAL = URI.create("http://127.0.0.1:4566");
  private final boolean local;

  PhotoConfiguration(Environment environment) {
    local = environment.matchesProfiles("local & !prod & !production");
  }

  @Bean
  S3Client photoClient(Settings settings) {
    var builder =
        S3Client.builder()
            .region(Region.of(settings.region()))
            .overrideConfiguration(
                c ->
                    c.apiCallTimeout(Duration.ofSeconds(10))
                        .apiCallAttemptTimeout(Duration.ofSeconds(4)));
    if (local) builder.endpointOverride(LOCAL).forcePathStyle(true);
    return builder.build();
  }

  @Bean
  S3Presigner photoPresigner(Settings settings) {
    var builder = S3Presigner.builder().region(Region.of(settings.region()));
    if (local)
      builder
          .endpointOverride(LOCAL)
          .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
    return builder.build();
  }
}
