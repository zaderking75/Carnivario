package duocuc.cl.rodrigo.carniverocrud.restock.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.streams.StreamsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.KafkaStreamsConfiguration;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RestockKafkaConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(ObjectMapper.class, () -> new ObjectMapper())
            // Streams no arranca: solo se revisa la configuración y no hace falta un broker.
            .withBean(BeanPostProcessor.class, () -> new BeanPostProcessor() {
                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) {
                    if (bean instanceof StreamsBuilderFactoryBean factory) {
                        factory.setAutoStartup(false);
                    }
                    return bean;
                }
            })
            .withUserConfiguration(RestockKafkaConfig.class)
            .withPropertyValues("spring.kafka.bootstrap-servers=kafka.test.invalid:9092");

    @Test
    void streamsInternalTopicsUseKafkaTopicReplicas() {
        runner.withPropertyValues("KAFKA_TOPIC_REPLICAS=3")
                .run(context -> assertEquals(3, replicationFactor(context.getBean(KafkaStreamsConfiguration.class))));
    }

    @Test
    void replicationFactorDefaultsToOneForLocalDevelopment() {
        runner.run(context ->
                assertEquals(1, replicationFactor(context.getBean(KafkaStreamsConfiguration.class))));
    }

    private static Object replicationFactor(KafkaStreamsConfiguration configuration) {
        return configuration.asProperties().get(StreamsConfig.REPLICATION_FACTOR_CONFIG);
    }
}
