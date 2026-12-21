package com.harrystation.ingest.data.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum WhereOperator {
    EQ("eq"),
    IN("in"),
    IS_NULL("isNull"),
    IS_NOT_NULL("isNotNull");

    private final String json;

    WhereOperator(String json) {
        this.json = json;
    }

    @JsonValue
    public String json() {
        return json;
    }

    @JsonCreator
    public static WhereOperator fromJson(String value) {
        for (WhereOperator operator : values()) {
            if (operator.json.equals(value)) {
                return operator;
            }
        }
        throw new IllegalArgumentException("Unsupported where operator: " + value);
    }
}
