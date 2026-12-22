package com.harrystation.ingest.input;

import com.harrystation.ingest.data.dto.DataOperation;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class JsonInputPlugin implements InputPlugin {

    private static final InputPluginDescriptor DESCRIPTOR = new InputPluginDescriptor(
        "json",
        "JSON",
        "1",
        List.of("application/json"),
        List.of(
            DataOperation.INSERT,
            DataOperation.SELECT,
            DataOperation.UPDATE,
            DataOperation.DELETE),
        "builtin");

    @Override
    public InputPluginDescriptor descriptor() {
        return DESCRIPTOR;
    }
}
