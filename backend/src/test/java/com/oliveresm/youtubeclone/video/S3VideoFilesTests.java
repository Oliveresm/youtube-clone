package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliveresm.youtubeclone.config.AwsProperties;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Object;

class S3VideoFilesTests {

    private static final String BUCKET = "test-processed";
    private static final AwsProperties PROPERTIES = new AwsProperties("us-east-1", "test-raw", BUCKET);

    private final UUID video = UUID.randomUUID();
    private final FakeS3 s3 = new FakeS3();
    private final S3VideoFiles files = new S3VideoFiles(s3, PROPERTIES);

    @Test
    void deletesEveryPageAndNothingElse() {
        addFiles(2500);
        Set<String> others = Set.of(
                "videos/" + UUID.randomUUID() + "/master.m3u8", "videos/" + video + "0/master.m3u8", "other.txt");
        s3.keys.addAll(others);

        files.deleteAll(video);

        assertThat(s3.keys).isEqualTo(others);
        assertThat(s3.deletedPerCall).containsExactly(1000, 1000, 500);
    }

    @Test
    void aVideoWithoutFilesIsNotAnError() {
        files.deleteAll(video);

        assertThat(s3.deletedPerCall).isEmpty();
    }

    @Test
    void reportsFilesThatS3DidNotDeleteAfterTryingTheRest() {
        addFiles(1500);
        String locked = s3.keys.first();
        s3.undeletable.add(locked);

        assertThatThrownBy(() -> files.deleteAll(video))
                .hasMessageContaining(video.toString())
                .hasMessageContaining(locked)
                .hasMessageContaining("AccessDenied");

        assertThat(s3.keys).containsExactly(locked);
    }

    @Test
    void aFailedListingIsNotHidden() {
        s3.down = true;

        assertThatThrownBy(() -> files.deleteAll(video)).isInstanceOf(SdkClientException.class);
    }

    @Test
    void onlyTheLocalProfileReplacesS3() {
        var context = new ApplicationContextRunner()
                .withBean(S3Client.class, FakeS3::new)
                .withBean(AwsProperties.class, () -> PROPERTIES)
                .withUserConfiguration(S3VideoFiles.class, LocalVideoFiles.class);

        context.run(app -> assertThat(app).getBean(VideoFiles.class).isInstanceOf(S3VideoFiles.class));
        context.withPropertyValues("spring.profiles.active=local")
                .run(app -> assertThat(app).getBean(VideoFiles.class).isInstanceOf(LocalVideoFiles.class));
    }

    private void addFiles(int count) {
        for (int i = 0; i < count; i++) {
            s3.keys.add("videos/" + video + "/720p/segment_%05d.ts".formatted(i));
        }
    }

    /** A bucket in memory with the limits of S3: 1000 files per call, in alphabetical order. */
    private static class FakeS3 implements S3Client {

        private static final int MAX_PER_CALL = 1000;

        final TreeSet<String> keys = new TreeSet<>();
        final Set<String> undeletable = new HashSet<>();
        final List<Integer> deletedPerCall = new ArrayList<>();
        boolean down;

        @Override
        public ListObjectsV2Response listObjectsV2(ListObjectsV2Request request) {
            if (down) {
                throw SdkClientException.create("S3 is down");
            }
            assertThat(request.bucket()).isEqualTo(BUCKET);
            List<String> found = keys.stream()
                    .filter(key -> key.startsWith(request.prefix()))
                    .filter(key -> request.continuationToken() == null
                            || key.compareTo(request.continuationToken()) > 0)
                    .toList();
            List<String> page = found.subList(0, Math.min(MAX_PER_CALL, found.size()));
            boolean truncated = found.size() > page.size();
            return ListObjectsV2Response.builder()
                    .contents(page.stream().map(key -> S3Object.builder().key(key).build()).toList())
                    .isTruncated(truncated)
                    .nextContinuationToken(truncated ? page.get(page.size() - 1) : null)
                    .build();
        }

        @Override
        public DeleteObjectsResponse deleteObjects(DeleteObjectsRequest request) {
            assertThat(request.bucket()).isEqualTo(BUCKET);
            List<String> requested = request.delete().objects().stream().map(ObjectIdentifier::key).toList();
            assertThat(requested).hasSizeBetween(1, MAX_PER_CALL);
            deletedPerCall.add(requested.size());
            List<S3Error> errors = new ArrayList<>();
            for (String key : requested) {
                if (undeletable.contains(key)) {
                    errors.add(S3Error.builder().key(key).code("AccessDenied").build());
                } else {
                    keys.remove(key);
                }
            }
            return DeleteObjectsResponse.builder().errors(errors).build();
        }

        @Override
        public String serviceName() {
            return "s3";
        }

        @Override
        public void close() {}
    }
}
