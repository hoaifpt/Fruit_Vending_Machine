package com.fruitmachine.backend.customerreport.enums;

/** Issue #114: the two public forms; each accepts only its own types. */
public enum ReportForm {
    /** Link of one order: complaints that may lead to a refund. */
    ORDER,
    /** Link of a machine: something is wrong with it. */
    MACHINE
}
