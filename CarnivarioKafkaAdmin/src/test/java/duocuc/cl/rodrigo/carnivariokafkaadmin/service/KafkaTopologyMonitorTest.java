package duocuc.cl.rodrigo.carnivariokafkaadmin.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;

import duocuc.cl.rodrigo.carnivariokafkaadmin.config.KafkaNames;
import duocuc.cl.rodrigo.carnivariokafkaadmin.config.KafkaTopologyConfig;
import duocuc.cl.rodrigo.carnivariokafkaadmin.controller.KafkaHealthController;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeTopicsResult;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaAdmin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KafkaTopologyMonitorTest {
    Admin admin;
    KafkaAdmin kafkaAdmin;
    DescribeTopicsResult result;
    KafkaTopologyMonitor monitor;
    Map<String, TopicDescription> topics;

    @BeforeEach
    void setUp() {
        admin = mock(Admin.class);
        kafkaAdmin = mock(KafkaAdmin.class);
        result = mock(DescribeTopicsResult.class);
        when(admin.describeTopics(KafkaNames.APPLICATION_TOPICS)).thenReturn(result);
        monitor = new KafkaTopologyMonitor(admin, kafkaAdmin, new KafkaTopologyConfig().applicationTopicDefinitions(3, 1), 1);
        topics = new HashMap<>();
        KafkaNames.APPLICATION_TOPICS.forEach(name -> topics.put(name, topic(name, 3, true)));
        when(result.allTopicNames()).thenAnswer(invocation -> KafkaFuture.completedFuture(topics));
    }

    @Test
    void healthyTopologyReturns200AndNeedsNoMutation() {
        assertTrue(monitor.isReady());
        assertEquals(200, new KafkaHealthController(monitor).readiness().getStatusCode().value());
        monitor.reconcile();
        verifyNoInteractions(kafkaAdmin);
    }

    @Test
    void missingTopicReturns503AndReconciliationRestoresIt() {
        topics.remove(KafkaNames.PEDIDOS);
        assertEquals(503, new KafkaHealthController(monitor).readiness().getStatusCode().value());
        doAnswer(invocation -> {
            topics.put(KafkaNames.PEDIDOS, topic(KafkaNames.PEDIDOS, 3, true));
            return null;
        }).when(kafkaAdmin).createOrModifyTopics(any(NewTopic[].class));
        monitor.reconcile();
        verify(kafkaAdmin).createOrModifyTopics(any(NewTopic[].class));
        assertTrue(monitor.isReady());
    }

    @Test
    void brokerFailureDoesNotReportReadyOrStopFutureReconciliation() {
        var failed = new KafkaFutureImpl<Map<String, TopicDescription>>();
        failed.completeExceptionally(new TimeoutException());
        when(result.allTopicNames()).thenReturn(failed);
        doThrow(new org.springframework.kafka.KafkaException("unavailable"))
                .when(kafkaAdmin).createOrModifyTopics(any(NewTopic[].class));
        assertFalse(monitor.isReady());
        assertDoesNotThrow(monitor::reconcile);
    }

    @Test
    void unavailableLeaderOrInsufficientPartitionsIsNotReady() {
        topics.put(KafkaNames.PEDIDOS, topic(KafkaNames.PEDIDOS, 3, false));
        assertFalse(monitor.isReady());
        topics.put(KafkaNames.PEDIDOS, topic(KafkaNames.PEDIDOS, 1, true));
        assertFalse(monitor.isReady());
    }

    @Test
    void incompatibleRestockPartitionCountsAreNotReady() {
        topics.put(KafkaNames.RESTOCK_REQUESTED, topic(KafkaNames.RESTOCK_REQUESTED, 4, true));
        assertFalse(monitor.isReady());
    }

    private TopicDescription topic(String name, int partitions, boolean available) {
        var node = new Node(1, "localhost", 9092);
        return new TopicDescription(name, false, IntStream.range(0, partitions)
                .mapToObj(id -> new TopicPartitionInfo(id, available ? node : Node.noNode(),
                        List.of(node), available ? List.of(node) : List.of())).toList());
    }
}
