package duocuc.cl.rodrigo.carnivariokafkaadmin.controller;

import java.util.List;

import duocuc.cl.rodrigo.carnivariokafkaadmin.dto.TopicRequest;
import duocuc.cl.rodrigo.carnivariokafkaadmin.service.KafkaAdminService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/kafka/topics")
public class KafkaAdminController {
    private final KafkaAdminService service;

    public KafkaAdminController(KafkaAdminService service) {
        this.service = service;
    }

    @GetMapping
    public List<String> listTopics() {
        return service.listTopics();
    }

    @GetMapping("/{name}")
    public KafkaAdminService.TopicState getTopic(@PathVariable String name) {
        return service.getTopic(name);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public void createTopic(@Valid @RequestBody TopicRequest request) {
        service.createTopic(request);
    }

    @DeleteMapping("/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTopic(@PathVariable String name) {
        service.deleteTopic(name);
    }
}
