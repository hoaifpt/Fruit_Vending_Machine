package com.fruitmachine.backend.realtime.service;

import java.util.concurrent.atomic.LongAdder;

/** Counts since the last log line (never who or what). */
public class RealtimeStats {
    public final LongAdder sent = new LongAdder();
    public final LongAdder coalesced = new LongAdder();
    public final LongAdder reduced = new LongAdder();
    public final LongAdder failedAuth = new LongAdder();
}
