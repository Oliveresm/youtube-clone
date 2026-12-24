package com.oliveresm.youtubeclone;

import java.net.URI;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** A real ElasticMQ, the same version as compose.yaml, shared by every test. Testcontainers removes it at the end. */
public final class TestQueues {

    private static final GenericContainer<?> elasticmq = new GenericContainer<>("softwaremill/elasticmq-native:1.7.1")
            .withExposedPorts(9324)
            .waitingFor(Wait.forListeningPort());

    private static final SqsClient sqs;

    static {
        elasticmq.start();
        sqs = client(host(), port());
    }

    private TestQueues() {}

    /** A new queue and its DLQ. */
    public record Queue(String url, String dlqUrl) {

        public void send(String body) {
            sqs.sendMessage(request -> request.queueUrl(url).messageBody(body));
        }

        /** Waiting or being processed. */
        public int size() {
            return count(url);
        }

        public int dlqSize() {
            return count(dlqUrl);
        }
    }

    public static Queue create(int visibilitySeconds, int maxReceiveCount) {
        String name = "status-" + UUID.randomUUID();
        String dlqUrl = create(name + "-dlq", Map.of());
        String url = create(name, Map.of(
                QueueAttributeName.VISIBILITY_TIMEOUT, String.valueOf(visibilitySeconds),
                QueueAttributeName.REDRIVE_POLICY,
                "{\"deadLetterTargetArn\":\"arn:aws:sqs:elasticmq:000000000000:" + name
                        + "-dlq\",\"maxReceiveCount\":" + maxReceiveCount + "}"));
        return new Queue(url, dlqUrl);
    }

    private static String create(String name, Map<QueueAttributeName, String> attributes) {
        sqs.createQueue(request -> request.queueName(name).attributes(attributes));
        // The URL that ElasticMQ answers does not have the port of the host
        return "http://" + host() + ":" + port() + "/000000000000/" + name;
    }

    private static int count(String url) {
        Map<QueueAttributeName, String> attributes = sqs.getQueueAttributes(
                        request -> request.queueUrl(url).attributeNames(QueueAttributeName.ALL))
                .attributes();
        return Integer.parseInt(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                + Integer.parseInt(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
    }

    public static String host() {
        return elasticmq.getHost();
    }

    public static int port() {
        return elasticmq.getMappedPort(9324);
    }

    public static SqsClient client(String host, int port) {
        return SqsClient.builder()
                .region(Region.US_EAST_1)
                .endpointOverride(URI.create("http://" + host + ":" + port))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("fake", "fake")))
                .build();
    }
}
