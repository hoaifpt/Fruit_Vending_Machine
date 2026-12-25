package com.fruitmachine.backend.audit.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The changed fields of one edit, before and after. An edit that changes nothing writes no row. */
public final class AuditChanges {
    private final ObjectNode before = JsonNodeFactory.instance.objectNode();
    private final ObjectNode after = JsonNodeFactory.instance.objectNode();

    public AuditChanges field(String name, Object from, Object to) {
        if (same(from, to)) return this;
        before.put(name, text(from));
        after.put(name, text(to));
        return this;
    }

    /** That a field changed, without its values (contact data). */
    public AuditChanges hidden(String name, Object from, Object to) {
        if (!same(from, to)) after.put(name + "Changed", true);
        return this;
    }

    /** @param slotCode the column of a machine the edit is about; null for none */
    public void write(AuditWriter writer, String action, String entityType, UUID entityId, String slotCode) {
        if (after.isEmpty()) return;
        if (slotCode != null) after.put("slotCode", slotCode);
        writer.write(action, entityType, entityId, before, after);
    }

    private static boolean same(Object from, Object to) {
        return from instanceof BigDecimal a && to instanceof BigDecimal b ? a.compareTo(b) == 0 : Objects.equals(from, to);
    }

    private static String text(Object value) {
        return value == null ? null : AuditWriter.text(value instanceof BigDecimal number ? number.stripTrailingZeros().toPlainString() : value.toString());
    }
}
