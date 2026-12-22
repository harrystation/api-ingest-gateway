package com.harrystation.ingest.input;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class InputPluginRegistry {

    private final Map<String, InputPlugin> plugins;

    public InputPluginRegistry(List<InputPlugin> plugins) {
        Map<String, InputPlugin> discovered = new TreeMap<>();
        for (InputPlugin plugin : plugins) {
            InputPluginDescriptor descriptor = plugin.descriptor();
            if (descriptor.code() == null || descriptor.code().isBlank()) {
                throw new IllegalStateException("输入插件 code 不能为空");
            }
            if (discovered.putIfAbsent(descriptor.code(), plugin) != null) {
                throw new IllegalStateException("输入插件 code 重复: " + descriptor.code());
            }
        }
        this.plugins = Map.copyOf(discovered);
    }

    public List<InputPluginDescriptor> list() {
        return plugins.values().stream()
            .map(InputPlugin::descriptor)
            .sorted((left, right) -> left.code().compareTo(right.code()))
            .toList();
    }

    public Optional<InputPlugin> find(String code) {
        return Optional.ofNullable(code == null ? null : plugins.get(code));
    }

    public InputPlugin require(String code) {
        if (code == null || code.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_NOT_FOUND", "输入插件不存在");
        }
        InputPlugin plugin = plugins.get(code);
        if (plugin == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_NOT_FOUND", "输入插件不存在");
        }
        return plugin;
    }

    public void requireSupportsOperations(String code, Collection<DataOperation> operations) {
        InputPlugin plugin = require(code);
        InputPluginDescriptor descriptor = plugin.descriptor();
        for (DataOperation operation : operations) {
            if (!descriptor.operations().contains(operation)) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "PLUGIN_OPERATION_UNSUPPORTED",
                    "输入插件不支持授权操作: " + operation);
            }
        }
    }

    public static InputPluginRegistry forTesting(InputPlugin... testPlugins) {
        return new InputPluginRegistry(List.of(testPlugins));
    }
}
