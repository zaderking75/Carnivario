package duocuc.cl.rodrigo.carnivariokafkaadmin.config;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class KafkaTopologyConfig {
    @Bean
    public List<NewTopic> applicationTopicDefinitions(
            @Value("${app.kafka.partitions:3}") int partitions,
            @Value("${app.kafka.replicas:1}") int replicas) {
        if (partitions < 1 || replicas < 1) {
            throw new IllegalArgumentException("Particiones y réplicas deben ser positivas");
        }
        return KafkaNames.APPLICATION_TOPICS.stream()
                .sorted()
                .map(name -> TopicBuilder.name(name).partitions(partitions).replicas(replicas).build())
                .toList();
    }

    @Bean
    public KafkaAdmin.NewTopics applicationTopics(
            @Qualifier("applicationTopicDefinitions") List<NewTopic> topics) {
        return new KafkaAdmin.NewTopics(topics.toArray(NewTopic[]::new));
    }

    @Bean(destroyMethod = "close")
    public Admin kafkaAdminClient(KafkaAdmin kafkaAdmin) {
        // Reutiliza bootstrap, SSL y SASL configurados por Spring Boot.
        return Admin.create(kafkaAdmin.getConfigurationProperties());
    }
}
