package com.oliveresm.youtubeclone.config;

import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param rawBucket bucket that receives the uploaded files
 * @param processedBucket bucket with the converted files
 */
@ConfigurationProperties("app.aws")
public record AwsProperties(String region, String rawBucket, String processedBucket) {

    private static final Pattern REGION = Pattern.compile("[a-z]{2}(-[a-z]+)+-\\d");
    // Without dots, which break HTTPS in the address of the bucket
    private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]");

    public AwsProperties {
        // A missing variable can arrive here as the literal text "${RAW_BUCKET}"
        if (region == null || !REGION.matcher(region).matches()) {
            throw new IllegalArgumentException("AWS_REGION is missing or is not a valid region");
        }
        requireBucket(rawBucket, "RAW_BUCKET");
        requireBucket(processedBucket, "PROCESSED_BUCKET");
    }

    private static void requireBucket(String name, String variable) {
        if (name == null || !BUCKET.matcher(name).matches()) {
            throw new IllegalArgumentException(variable + " is missing or is not a valid bucket name");
        }
    }
}
