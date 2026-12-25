package com.dailyupdates.media.infrastructure;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import com.dailyupdates.media.application.Storage;
import com.dailyupdates.media.domain.FileType;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Component
class S3Storage implements Storage {

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;

    S3Storage(StorageProperties properties) {
        Assert.hasText(properties.bucket(), "Set S3_BUCKET");
        this.bucket = properties.bucket();
        boolean ownEndpoint = properties.endpoint() != null && !properties.endpoint().isBlank();
        Region region = Region.of(properties.region());
        var client = S3Client.builder().region(region).credentialsProvider(credentials(properties)).forcePathStyle(ownEndpoint)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(2)))
                .overrideConfiguration(settings -> settings.apiCallAttemptTimeout(Duration.ofSeconds(5)).apiCallTimeout(Duration.ofSeconds(8)));
        var links = S3Presigner.builder().region(region).credentialsProvider(credentials(properties))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(ownEndpoint).build());
        if (ownEndpoint) {
            client.endpointOverride(URI.create(properties.endpoint()));
            links.endpointOverride(URI.create(properties.endpoint()));
        }
        this.s3 = client.build();
        this.presigner = links.build();
        if (properties.createBucket()) {
            createBucket();
        }
    }

    @Override
    public String uploadLink(String key, FileType type, long sizeBytes, Duration validFor) {
        return presigner.presignPutObject(link -> link.signatureDuration(validFor).putObjectRequest(put -> put
                .bucket(bucket).key(key).contentType(type.contentType()).contentLength(sizeBytes))).url().toString();
    }

    @Override
    public String downloadLink(String key, FileType type, String name, Duration validFor) {
        String disposition = (type == FileType.PDF ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(name, StandardCharsets.UTF_8).build().toString();
        return presigner.presignGetObject(link -> link.signatureDuration(validFor).getObjectRequest(get -> get
                .bucket(bucket).key(key).responseContentType(type.contentType()).responseContentDisposition(disposition)))
                .url().toString();
    }

    @Override
    public Optional<byte[]> read(String key, long maxBytes) {
        try {
            if (s3.headObject(head -> head.bucket(bucket).key(key)).contentLength() > maxBytes) {
                return Optional.empty();
            }
            return Optional.of(s3.getObjectAsBytes(get -> get.bucket(bucket).key(key)).asByteArray());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    @Override
    public void save(String key, FileType type, byte[] content) {
        s3.putObject(put -> put.bucket(bucket).key(key).contentType(type.contentType()), RequestBody.fromBytes(content));
    }

    @Override
    public void delete(String key) {
        s3.deleteObject(delete -> delete.bucket(bucket).key(key));
    }

    private void createBucket() {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException e) {
            s3.createBucket(create -> create.bucket(bucket));
        }
    }

    private static AwsCredentialsProvider credentials(StorageProperties properties) {
        return properties.accessKey() == null || properties.accessKey().isBlank()
                ? DefaultCredentialsProvider.builder().build()
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()));
    }
}
