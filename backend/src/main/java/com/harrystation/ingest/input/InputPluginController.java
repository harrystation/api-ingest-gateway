package com.harrystation.ingest.input;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/input-plugins")
public class InputPluginController {

    private final InputPluginRegistry registry;

    public InputPluginController(InputPluginRegistry registry) {
        this.registry = registry;
    }

    @GetMapping
    public List<InputPluginDescriptor> list() {
        return registry.list();
    }
}
