package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.AwsProperties;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;

@Component
@Profile("!local")
class S3VideoFiles implements VideoFiles {

    private final S3Client s3;
    private final String bucket;

    S3VideoFiles(S3Client s3, AwsProperties properties) {
        this.s3 = s3;
        this.bucket = properties.processedBucket();
    }

    @Override
    public void deleteAll(UUID videoId) {
        // Keys: docs/worker-contract.md section 5
        String prefix = "videos/" + videoId + "/";
        int failed = 0;
        S3Error firstError = null;
        // S3 lists and deletes at most 1000 files per call, so each page is one deletion
        for (ListObjectsV2Response page : s3.listObjectsV2Paginator(list -> list.bucket(bucket).prefix(prefix))) {
            List<ObjectIdentifier> files = page.contents().stream()
                    .map(file -> ObjectIdentifier.builder().key(file.key()).build())
                    .toList();
            if (files.isEmpty()) {
                continue;
            }
            DeleteObjectsResponse response =
                    s3.deleteObjects(request -> request.bucket(bucket).delete(delete -> delete.objects(files).quiet(true)));
            // S3 answers 200 even if it could not delete some files
            if (response.hasErrors() && !response.errors().isEmpty()) {
                failed += response.errors().size();
                firstError = firstError == null ? response.errors().get(0) : firstError;
            }
        }
        if (failed > 0) {
            throw new IllegalStateException("S3 did not delete " + failed + " files of video " + videoId
                    + ". First: " + firstError.key() + " " + firstError.code());
        }
    }
}
