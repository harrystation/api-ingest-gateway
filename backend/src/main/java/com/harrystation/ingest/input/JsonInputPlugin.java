package com.harrystation.ingest.input;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.data.parse.DataRequestJsonParser;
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

    private final DataRequestJsonParser parser;

    public JsonInputPlugin(DataRequestJsonParser parser) {
        this.parser = parser;
    }

    @Override
    public InputPluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public DataRequest parse(byte[] input) {
        return parser.parse(input);
    }
}
