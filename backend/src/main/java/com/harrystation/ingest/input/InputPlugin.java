package com.harrystation.ingest.input;

import com.harrystation.ingest.data.dto.DataRequest;

public interface InputPlugin {

    InputPluginDescriptor descriptor();

    /**
     * Converts a bounded raw request body into the frozen DataRequest DTO.
     * Parsing must not execute SQL or resolve token/table permissions.
     */
    DataRequest parse(byte[] input);
}
