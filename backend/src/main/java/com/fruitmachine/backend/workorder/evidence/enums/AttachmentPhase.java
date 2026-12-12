package com.fruitmachine.backend.workorder.evidence.enums;

/** When a work order photo was taken. CHECK_IN and CHECK_OUT (issue #109) come only with a check-in / check-out; the others are optional. */
public enum AttachmentPhase {
    AT_MACHINE, BEFORE, AFTER, CHECKLIST, CHECK_IN, CHECK_OUT
}
