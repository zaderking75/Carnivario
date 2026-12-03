package duocuc.cl.rodrigo.carnivariokafkaadmin;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import duocuc.cl.rodrigo.carnivariokafkaadmin.config.KafkaNames;
import duocuc.cl.rodrigo.carnivariokafkaadmin.service.KafkaTopologyMonitor;
import org.apache.kafka.clients.admin.Admin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.kafka.reconcile.initial-delay-ms=3600000")
@AutoConfigureMockMvc
@EmbeddedKafka(kraft = true, partitions = 3, bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = {"auto.create.topics.enable=false", "delete.topic.enable=true"})
@DirtiesContext
class KafkaAdminIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired Admin admin;
    @Autowired KafkaAdmin kafkaAdmin;
    @Autowired KafkaTopologyMonitor monitor;

    @Test
    void startupProvisionsAllSixTopicsAndCanRunAgain() throws Exception {
        mvc.perform(get("/api/kafka/health/readiness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        var names = Set.of("carnivario.pedidos", "carnivario.pedidos.dlt", "restock.requested",
                "restock.cancelled", "plant.listed", "restock.notification.due");
        assertEquals(names, KafkaNames.APPLICATION_TOPICS);
        assertTrue(kafkaAdmin.initialize());
        var descriptions = admin.describeTopics(names).allTopicNames().get(10, TimeUnit.SECONDS);
        for (var description : descriptions.values()) {
            assertEquals(3, description.partitions().size());
            description.partitions().forEach(partition -> assertEquals(1, partition.replicas().size()));
        }
        mvc.perform(get("/api/kafka/topics/carnivario.pedidos"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("carnivario.pedidos"))
                .andExpect(jsonPath("$.partitions").value(3))
                .andExpect(jsonPath("$.partitionDetails.length()").value(3));
        mvc.perform(get("/api/kafka/topics"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", org.hamcrest.Matchers.hasItems(names.toArray())));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "La eliminación de logs de Kafka requiere Linux")
    void missingApplicationTopicIsUnreadyAndRecoveredWithoutRestart() throws Exception {
        admin.deleteTopics(List.of(KafkaNames.PEDIDOS_DLT)).all().get(10, TimeUnit.SECONDS);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).untilAsserted(() ->
                mvc.perform(get("/api/kafka/health/readiness")).andExpect(status().isServiceUnavailable()));
        monitor.reconcile();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).untilAsserted(() ->
                mvc.perform(get("/api/kafka/health/readiness")).andExpect(status().isOk()));
        assertEquals(3, admin.describeTopics(List.of(KafkaNames.PEDIDOS_DLT)).allTopicNames()
                .get(10, TimeUnit.SECONDS).get(KafkaNames.PEDIDOS_DLT).partitions().size());
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Kafka no puede renombrar logs abiertos al borrar tópicos en Windows; probar con Docker")
    void demoTopicLifecycleUsesTheBrokerAndReportsDuplicateAndMissingTopics() throws Exception {
        String name = "demo.lifecycle-" + UUID.randomUUID();
        String body = "{\"name\":\"" + name + "\",\"partitions\":2,\"replicas\":1}";
        mvc.perform(post("/api/kafka/topics").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        try {
            mvc.perform(get("/api/kafka/topics/" + name)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.partitions").value(2))
                    .andExpect(jsonPath("$.partitionDetails[0].replicas.length()").value(1));
            mvc.perform(post("/api/kafka/topics").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isConflict());
        } finally {
            mvc.perform(delete("/api/kafka/topics/" + name)).andExpect(status().isNoContent());
        }
        // Describe no puede volver a crear el tópico: el broker tiene auto-create deshabilitado.
        mvc.perform(get("/api/kafka/topics/demo.missing-" + UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(delete("/api/kafka/topics/demo.missing-" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    @Test
    void businessAndInternalTopicsAreProtectedFromMutations() throws Exception {
        for (String name : KafkaNames.APPLICATION_TOPICS) {
            mvc.perform(delete("/api/kafka/topics/" + name)).andExpect(status().isForbidden());
            mvc.perform(post("/api/kafka/topics").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"" + name + "\",\"partitions\":1,\"replicas\":1}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(delete("/api/kafka/topics/__consumer_offsets")).andExpect(status().isForbidden());
        mvc.perform(get("/api/kafka/topics/__consumer_offsets")).andExpect(status().isForbidden());
    }

    @Test
    void malformedRequestsDoNotReachTheBroker() throws Exception {
        for (String body : List.of("{}", "{", "{\"name\":\"demo.bad\"}",
                "{\"name\":\"demo.bad/name\",\"partitions\":1,\"replicas\":1}",
                "{\"name\":\"demo.bad\",\"partitions\":0,\"replicas\":1}",
                "{\"name\":\"demo.bad\",\"partitions\":1,\"replicas\":0}",
                "{\"name\":\"demo.bad\",\"partitions\":101,\"replicas\":1}")) {
            mvc.perform(post("/api/kafka/topics").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }
        mvc.perform(post("/api/kafka/topics").contentType(MediaType.TEXT_PLAIN).content("test"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(put("/api/kafka/topics").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed());
    }
}
