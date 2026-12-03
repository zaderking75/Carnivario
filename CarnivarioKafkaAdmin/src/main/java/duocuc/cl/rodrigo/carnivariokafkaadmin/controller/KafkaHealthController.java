package duocuc.cl.rodrigo.carnivariokafkaadmin.controller;

import java.util.Map;

import duocuc.cl.rodrigo.carnivariokafkaadmin.service.KafkaTopologyMonitor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class KafkaHealthController {
    private final KafkaTopologyMonitor monitor;

    public KafkaHealthController(KafkaTopologyMonitor monitor) {
        this.monitor = monitor;
    }

    @GetMapping("/api/kafka/health/readiness")
    public ResponseEntity<Map<String, String>> readiness() {
        boolean ready = monitor.isReady();
        return ResponseEntity.status(ready ? 200 : 503).body(Map.of("status", ready ? "UP" : "DOWN"));
    }
}
