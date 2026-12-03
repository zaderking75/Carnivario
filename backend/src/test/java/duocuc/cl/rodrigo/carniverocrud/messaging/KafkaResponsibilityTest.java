package duocuc.cl.rodrigo.carniverocrud.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.clients.producer.ProducerRecord;
import java.util.concurrent.CompletableFuture;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.support.SendResult;
import org.springframework.kafka.listener.DefaultErrorHandler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class KafkaResponsibilityTest {
    @Test
    void backendRetainsClientConfigurationWithoutProvisioningTopics() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withUserConfiguration(KafkaConfig.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.getBeansOfType(NewTopic.class).isEmpty());
                    assertTrue(context.getBeansOfType(KafkaAdmin.NewTopics.class).isEmpty());
                    assertEquals("false", context.getEnvironment().getProperty("spring.kafka.admin.auto-create"));
                    assertEquals("false", context.getEnvironment().getProperty(
                            "spring.kafka.consumer.properties.allow.auto.create.topics"));
                    assertEquals(1, context.getBeansOfType(DefaultErrorHandler.class).size());
                });
    }

    @Test
    void invalidOrdersStillGoDirectlyToDltOnTheOriginalPartition() {
        @SuppressWarnings("unchecked") KafkaOperations<Object, Object> template = mock(KafkaOperations.class);
        @SuppressWarnings("unchecked") var consumer = mock(org.apache.kafka.clients.consumer.Consumer.class);
        when(consumer.partitionsFor(eq(KafkaConfig.TOPIC_PEDIDOS_DLT), any(java.time.Duration.class))).thenReturn(
                java.util.stream.IntStream.range(0, 3).mapToObj(partition -> new PartitionInfo(
                        KafkaConfig.TOPIC_PEDIDOS_DLT, partition, null, new Node[0], new Node[0])).toList());
        when(template.send(any(ProducerRecord.class))).thenReturn(
                CompletableFuture.completedFuture(mock(SendResult.class)));
        var handler = new KafkaConfig().kafkaErrorHandler(template);
        var record = new ConsumerRecord<String, PedidoConfirmadoEvent>(KafkaConfig.TOPIC_PEDIDOS, 2, 7, "12", null);
        var exception = new IllegalArgumentException("invalid order");
        assertTrue(handler.handleOne(exception, record, consumer,
                mock(org.springframework.kafka.listener.MessageListenerContainer.class)));
        @SuppressWarnings("unchecked") ArgumentCaptor<ProducerRecord<Object, Object>> sent =
                ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(sent.capture());
        assertEquals("carnivario.pedidos.dlt", sent.getValue().topic());
        assertEquals(2, sent.getValue().partition());
        assertEquals("12", sent.getValue().key());
        assertThrows(IllegalArgumentException.class, () -> new AuditoriaPedidosListener().onPedido(record));
    }
}
