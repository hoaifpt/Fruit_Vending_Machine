package com.fruitmachine.backend.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Issue #147: reads the list form of fieldErrors. */
public final class ErrorBodies {
    private ErrorBodies() {
    }

    /** field → message of an error body (the first item of each field), as the object fieldErrors were before issue #147. */
    public static ObjectNode byField(JsonNode body) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        for (JsonNode item : body.path("fieldErrors")) {
            String field = item.path("field").asText();
            if (!out.has(field)) out.set(field, item.path("message"));
        }
        return out;
    }

    /** The field error item of a field, or a missing node. */
    public static JsonNode field(JsonNode body, String field) {
        for (JsonNode item : body.path("fieldErrors")) if (field.equals(item.path("field").asText())) return item;
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }
}
