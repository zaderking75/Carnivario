package duocuc.cl.rodrigo.carnivariokafkaadmin.service;

import java.util.Map;
import java.util.List;
import java.util.concurrent.TimeUnit;

import duocuc.cl.rodrigo.carnivariokafkaadmin.config.KafkaNames;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class KafkaTopologyMonitor {
    private static final Logger log = LoggerFactory.getLogger(KafkaTopologyMonitor.class);
    private final Admin admin;
    private final KafkaAdmin kafkaAdmin;
    private final NewTopic[] expectedTopics;
    private final int timeoutSeconds;

    public KafkaTopologyMonitor(Admin admin, KafkaAdmin kafkaAdmin,
            @Qualifier("applicationTopicDefinitions") List<NewTopic> topics,
            @Value("${app.kafka.readiness-timeout-seconds:5}") int timeoutSeconds) {
        this.admin = admin;
        this.kafkaAdmin = kafkaAdmin;
        this.expectedTopics = topics.toArray(NewTopic[]::new);
        this.timeoutSeconds = timeoutSeconds;
    }

    // Consulta real en cada probe: no conserva un UP obsoleto si el broker pierde datos.
    public boolean isReady() {
        try {
            Map<String, TopicDescription> actual = admin.describeTopics(KafkaNames.APPLICATION_TOPICS)
                    .allTopicNames().get(timeoutSeconds, TimeUnit.SECONDS);
            for (NewTopic expected : expectedTopics) {
                TopicDescription topic = actual.get(expected.name());
                if (topic == null || topic.partitions().size() < expected.numPartitions()) return false;
                if (topic.partitions().stream().anyMatch(partition ->
                        partition.leader() == null || partition.leader().id() < 0
                        || partition.replicas().size() < expected.replicationFactor()
                        || partition.isr().isEmpty())) return false;
            }
            int requested = actual.get(KafkaNames.RESTOCK_REQUESTED).partitions().size();
            return requested == actual.get(KafkaNames.RESTOCK_CANCELLED).partitions().size()
                    && requested == actual.get(KafkaNames.PLANT_LISTED).partitions().size()
                    && actual.get(KafkaNames.PEDIDOS_DLT).partitions().size()
                       >= actual.get(KafkaNames.PEDIDOS).partitions().size();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception exception) {
            return false;
        }
    }

    @Scheduled(initialDelayString = "${app.kafka.reconcile.initial-delay-ms:30000}",
            fixedDelayString = "${app.kafka.reconcile.delay-ms:30000}")
    public void reconcile() {
        if (isReady()) return;
        try {
            // Idempotente: restaura tópicos faltantes, nunca borra ni vacía los existentes.
            kafkaAdmin.createOrModifyTopics(expectedTopics);
            if (!isReady()) log.warn("La topología Kafka todavía no está disponible; se volverá a comprobar.");
        } catch (Exception exception) {
            log.warn("No se pudo reconciliar la topología Kafka; se reintentará. Tipo={}",
                    exception.getClass().getSimpleName());
        }
    }
}
