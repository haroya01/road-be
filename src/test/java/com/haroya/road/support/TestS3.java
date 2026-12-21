package com.haroya.road.support;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

public final class TestS3 implements ExecutionInterceptor {
  private static final GenericContainer<?> LOCALSTACK =
      new GenericContainer<>("localstack/localstack:4.4.0")
          .withEnv("SERVICES", "s3")
          .withExposedPorts(4566)
          .waitingFor(Wait.forLogMessage(".*Ready\\..*", 1));

  static {
    LOCALSTACK.start();
  }

  private final URI endpoint =
      URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
  private final StaticCredentialsProvider provider =
      StaticCredentialsProvider.create(
          AwsBasicCredentials.create(UUID.randomUUID().toString(), UUID.randomUUID().toString()));
  public final String bucket = "road-" + UUID.randomUUID();
  private final AtomicReference<Class<?>> failure = new AtomicReference<>();
  private final AtomicInteger reads = new AtomicInteger();

  private S3Client client;

  public int reads() {
    return reads.get();
  }

  public void failNext(Class<?> request) {
    failure.set(request);
  }

  @Override
  public void beforeExecution(Context.BeforeExecution context, ExecutionAttributes attributes) {
    if (context.request() instanceof GetObjectRequest) reads.incrementAndGet();
    if (failure.compareAndSet(context.request().getClass(), null))
      throw SdkClientException.create("unavailable");
  }

  public List<String> keys(String prefix) {
    return client.listObjectsV2(r -> r.bucket(bucket).prefix(prefix)).contents().stream()
        .map(o -> o.key())
        .toList();
  }

  S3Client client() {
    client =
        S3Client.builder()
            .endpointOverride(endpoint)
            .forcePathStyle(true)
            .region(Region.US_EAST_1)
            .credentialsProvider(provider)
            .overrideConfiguration(c -> c.addExecutionInterceptor(this))
            .build();
    client.createBucket(b -> b.bucket(bucket));
    return client;
  }

  S3Presigner presigner() {
    return S3Presigner.builder()
        .endpointOverride(endpoint)
        .region(Region.US_EAST_1)
        .credentialsProvider(provider)
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
        .build();
  }
}
