package duocuc.cl.rodrigo.carnivariokafkaadmin.service;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import duocuc.cl.rodrigo.carnivariokafkaadmin.config.KafkaNames;
import duocuc.cl.rodrigo.carnivariokafkaadmin.dto.TopicRequest;
import jakarta.validation.Validator;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.InvalidPartitionsException;
import org.apache.kafka.common.errors.InvalidReplicationFactorException;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.PolicyViolationException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class KafkaAdminService {
    private final Admin admin;
    private final Validator validator;
    private final int timeoutSeconds;

    public KafkaAdminService(Admin admin, Validator validator,
            @Value("${app.kafka.operation-timeout-seconds:10}") int timeoutSeconds) {
        this.admin = admin;
        this.validator = validator;
        this.timeoutSeconds = timeoutSeconds;
    }

    public void createTopic(TopicRequest request) {
        if (request == null || !validator.validate(request).isEmpty()) {
            throw new AdminOperationException(Failure.INVALID);
        }
        requireDemo(request.name());
        await(() -> admin.createTopics(List.of(new NewTopic(
                request.name(), request.partitions(), request.replicas()))).all());
    }

    public void deleteTopic(String name) {
        requireDemo(name);
        await(() -> admin.deleteTopics(List.of(name)).all());
    }

    public TopicState getTopic(String name) {
        requireReadable(name);
        var description = await(() -> admin.describeTopics(List.of(name)).allTopicNames()).get(name);
        return new TopicState(description.name(), description.partitions().size(),
                description.partitions().stream()
                        .map(partition -> new PartitionState(partition.partition(),
                                partition.leader() == null ? null : partition.leader().id(),
                                partition.replicas().stream().map(node -> node.id()).toList(),
                                partition.isr().stream().map(node -> node.id()).toList()))
                        .toList());
    }

    public List<String> listTopics() {
        return await(() -> admin.listTopics().names()).stream()
                .filter(name -> KafkaNames.APPLICATION_TOPICS.contains(name) || name.startsWith("demo."))
                .sorted().toList();
    }

    private void requireReadable(String name) {
        requireValidName(name);
        if (!KafkaNames.APPLICATION_TOPICS.contains(name) && !name.startsWith("demo.")) {
            throw new AdminOperationException(Failure.FORBIDDEN);
        }
    }

    private void requireDemo(String name) {
        requireValidName(name);
        if (!name.startsWith("demo.")) {
            throw new AdminOperationException(Failure.FORBIDDEN);
        }
    }

    private void requireValidName(String name) {
        if (name == null || name.length() > 249 || !name.matches(TopicRequest.NAME_PATTERN)
                || name.equals(".") || name.equals("..")) {
            throw new AdminOperationException(Failure.INVALID);
        }
    }

    private <T> T await(Supplier<KafkaFuture<T>> operation) {
        try {
            return operation.get().get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AdminOperationException(Failure.UNAVAILABLE);
        } catch (TimeoutException exception) {
            throw new AdminOperationException(Failure.UNAVAILABLE);
        } catch (ExecutionException exception) {
            throw new AdminOperationException(classify(exception.getCause()));
        } catch (KafkaException exception) {
            throw new AdminOperationException(classify(exception));
        }
    }

    private Failure classify(Throwable exception) {
        if (exception instanceof UnknownTopicOrPartitionException) return Failure.NOT_FOUND;
        if (exception instanceof TopicExistsException) return Failure.CONFLICT;
        if (exception instanceof AuthorizationException || exception instanceof PolicyViolationException) {
            return Failure.FORBIDDEN;
        }
        if (exception instanceof InvalidTopicException || exception instanceof InvalidPartitionsException
                || exception instanceof InvalidReplicationFactorException) return Failure.INVALID;
        return Failure.UNAVAILABLE;
    }

    public record TopicState(String name, int partitions, List<PartitionState> partitionDetails) { }
    public record PartitionState(int partition, Integer leader, List<Integer> replicas, List<Integer> inSyncReplicas) { }
    public enum Failure { INVALID, FORBIDDEN, NOT_FOUND, CONFLICT, UNAVAILABLE }

    public static final class AdminOperationException extends RuntimeException {
        private final Failure failure;

        public AdminOperationException(Failure failure) {
            super(failure.name());
            this.failure = failure;
        }

        public Failure failure() {
            return failure;
        }
    }
}
