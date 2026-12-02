package com.fruitmachine.backend.machine.kiosk.enums;

/** How a kiosk key was issued (issue #78). */
public enum KioskIssuedVia {
    /** POST /machines/{id}/kiosk-credentials, key shown to the administrator. */
    ADMIN,
    /** A one-time pairing code exchanged by the kiosk device (POST /public/kiosk-pairings). */
    PAIRING
}
