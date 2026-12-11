package io.reconcile.workspace.persistence;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Maps JSON evidence without inheriting JDBC's database-specific JSON wrapper types. */
@Component
public class DatabaseJson {

    private final ObjectMapper mapper;

    public DatabaseJson(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException error) {
            throw new IllegalStateException("Could not serialize workspace evidence", error);
        }
    }

    public JsonNode read(String value) {
        try {
            return mapper.readTree(value);
        } catch (JacksonException error) {
            throw new IllegalStateException("Invalid stored workspace evidence", error);
        }
    }
}
