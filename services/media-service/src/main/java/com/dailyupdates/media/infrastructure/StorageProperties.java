package com.dailyupdates.media.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param endpoint only for S3-compatible storage outside AWS */
@ConfigurationProperties("app.storage")
record StorageProperties(String bucket, String region, String endpoint, String accessKey, String secretKey, boolean createBucket) {
}
