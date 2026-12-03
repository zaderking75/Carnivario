package duocuc.cl.rodrigo.carnivariokafkaadmin.service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import duocuc.cl.rodrigo.carnivariokafkaadmin.dto.TopicRequest;
import duocuc.cl.rodrigo.carnivariokafkaadmin.service.KafkaAdminService.AdminOperationException;
import duocuc.cl.rodrigo.carnivariokafkaadmin.service.KafkaAdminService.Failure;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.CreateTopicsResult;
import org.apache.kafka.clients.admin.DeleteTopicsResult;
import org.apache.kafka.clients.admin.ListTopicsResult;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.InvalidReplicationFactorException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KafkaAdminServiceTest {
    private Admin admin;
    private KafkaAdminService service;
    private ValidatorFactory validators;

    @BeforeEach
    void setUp() {
        admin = mock(Admin.class);
        validators = Validation.buildDefaultValidatorFactory();
        service = new KafkaAdminService(admin, validators.getValidator(), 1);
    }

    @AfterEach
    void close() {
        validators.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"carnivario.pedidos", "restock.requested", "__consumer_offsets",
            "carnivario-restock-matcher-restock-waitlist-store-changelog", "other.topic"})
    void forbidsMutationsOutsideDemoBeforeContactingKafka(String name) {
        assertFailure(Failure.FORBIDDEN, () -> service.deleteTopic(name));
        assertFailure(Failure.FORBIDDEN, () -> service.createTopic(new TopicRequest(name, 3, (short) 1)));
        verifyNoInteractions(admin);
    }

    @Test
    void serviceAlsoValidatesDirectCalls() {
        assertFailure(Failure.INVALID, () -> service.createTopic(null));
        assertFailure(Failure.INVALID, () -> service.createTopic(new TopicRequest("demo.bad", null, (short) 1)));
        assertFailure(Failure.INVALID, () -> service.createTopic(new TopicRequest("demo.bad", 0, (short) 1)));
        assertFailure(Failure.INVALID, () -> service.deleteTopic("demo.bad/name"));
        verifyNoInteractions(admin);
    }

    static Stream<Arguments> brokerFailures() {
        return Stream.of(
                Arguments.of(new TopicExistsException("private broker detail"), Failure.CONFLICT),
                Arguments.of(new UnknownTopicOrPartitionException("private broker detail"), Failure.NOT_FOUND),
                Arguments.of(new TopicAuthorizationException("private broker detail"), Failure.FORBIDDEN),
                Arguments.of(new InvalidReplicationFactorException("private broker detail"), Failure.INVALID),
                Arguments.of(new org.apache.kafka.common.errors.TimeoutException("private broker detail"), Failure.UNAVAILABLE));
    }

    @ParameterizedTest
    @MethodSource("brokerFailures")
    void translatesAsynchronousBrokerFailures(Throwable cause, Failure expected) {
        var result = mock(CreateTopicsResult.class);
        var future = new KafkaFutureImpl<Void>();
        future.completeExceptionally(cause);
        when(result.all()).thenReturn(future);
        when(admin.createTopics(any())).thenReturn(result);
        assertFailure(expected, () -> service.createTopic(new TopicRequest("demo.test", 1, (short) 1)));
    }

    @Test
    void boundsWaitingForAnUnresponsiveBroker() throws Exception {
        var result = mock(DeleteTopicsResult.class);
        @SuppressWarnings("unchecked") KafkaFuture<Void> future = mock(KafkaFuture.class);
        when(result.all()).thenReturn(future);
        when(admin.deleteTopics(List.of("demo.test"))).thenReturn(result);
        when(future.get(1, TimeUnit.SECONDS)).thenThrow(new TimeoutException());
        assertFailure(Failure.UNAVAILABLE, () -> service.deleteTopic("demo.test"));
    }

    @Test
    void restoresInterruptionWhenRequestIsCancelled() throws Exception {
        var result = mock(DeleteTopicsResult.class);
        @SuppressWarnings("unchecked") KafkaFuture<Void> future = mock(KafkaFuture.class);
        when(result.all()).thenReturn(future);
        when(admin.deleteTopics(List.of("demo.test"))).thenReturn(result);
        when(future.get(1, TimeUnit.SECONDS)).thenThrow(new InterruptedException());
        try {
            assertFailure(Failure.UNAVAILABLE, () -> service.deleteTopic("demo.test"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void listsOnlyApplicationAndDemoTopics() {
        var result = mock(ListTopicsResult.class);
        when(result.names()).thenReturn(KafkaFuture.completedFuture(Set.of(
                "demo.example", "carnivario.pedidos", "__consumer_offsets", "other.topic")));
        when(admin.listTopics()).thenReturn(result);
        assertEquals(List.of("carnivario.pedidos", "demo.example"), service.listTopics());
    }

    private void assertFailure(Failure expected, Runnable operation) {
        var exception = assertThrows(AdminOperationException.class, operation::run);
        assertEquals(expected, exception.failure());
        assertEquals(expected.name(), exception.getMessage());
    }
}
