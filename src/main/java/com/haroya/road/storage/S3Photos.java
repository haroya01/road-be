package com.haroya.road.storage;

import com.haroya.road.common.ApiException;
import com.haroya.road.storage.api.PhotoObjects;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Component
class S3Photos implements PhotoObjects {
  private final S3Client client;
  private final S3Presigner signer;
  private final String bucket;

  S3Photos(S3Client client, S3Presigner signer, PhotoConfiguration.Settings settings) {
    this.client = client;
    this.signer = signer;
    bucket = settings.bucket();
  }

  @Override
  public void put(String key, byte[] jpeg) {
    try {
      client.putObject(
          b -> b.bucket(bucket).key(key).contentType("image/jpeg").cacheControl("no-store"),
          RequestBody.fromBytes(jpeg));
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public void copy(String from, String to) {
    try {
      client.copyObject(
          b -> b.sourceBucket(bucket).sourceKey(from).destinationBucket(bucket).destinationKey(to));
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  private static ApiException unavailable() {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "photo_storage_unavailable");
  }

  private GetObjectRequest request(String key) {
    return GetObjectRequest.builder().bucket(bucket).key(key).build();
  }

  @Override
  public Optional<byte[]> get(String key) {
    try {
      return Optional.of(client.getObjectAsBytes(request(key)).asByteArrayUnsafe());
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public InputStream open(String key) {
    try {
      return client.getObject(request(key));
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public URI presign(String key, Duration lifetime) {
    try {
      return signer
          .presignGetObject(b -> b.getObjectRequest(request(key)).signatureDuration(lifetime))
          .httpRequest()
          .getUri();
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public List<Stored> list(String prefix) {
    try {
      return client.listObjectsV2Paginator(b -> b.bucket(bucket).prefix(prefix)).contents().stream()
          .map(o -> new Stored(o.key(), o.size(), o.lastModified()))
          .toList();
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public URI presignUpload(String key, String type, long bytes, Duration lifetime) {
    try {
      return signer
          .presignPutObject(
              b ->
                  b.signatureDuration(lifetime)
                      .putObjectRequest(
                          p -> p.bucket(bucket).key(key).contentType(type).contentLength(bytes)))
          .httpRequest()
          .getUri();
    } catch (SdkException e) {
      throw unavailable();
    }
  }

  @Override
  public boolean delete(String key) {
    try {
      client.deleteObject(b -> b.bucket(bucket).key(key));
      return true;
    } catch (SdkException unavailable) {
      return false;
    }
  }
}
