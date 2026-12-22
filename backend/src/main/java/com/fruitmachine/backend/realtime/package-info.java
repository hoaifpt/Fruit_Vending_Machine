/**
 * Issue #183: the realtime channel (native WebSocket, {@code /ws/v1/realtime}, api-contract/realtime.md). It tells open screens what changed
 * (topic, id), never the data: they reload it through the REST API. Off unless {@code app.realtime.enabled=true}; no business flow depends on it.
 */
package com.fruitmachine.backend.realtime;
