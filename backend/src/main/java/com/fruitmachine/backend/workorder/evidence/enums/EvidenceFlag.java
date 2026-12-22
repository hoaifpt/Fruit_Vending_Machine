package com.fruitmachine.backend.workorder.evidence.enums;

/** Issue #82: signals shown next to a photo (attachments, work log); they never block anything. */
public enum EvidenceFlag {
    /** The photo carried no EXIF capture time (screenshot, edited or stripped file). */
    CAPTURE_TIME_MISSING,
    /** The EXIF capture time is more than the tolerance (30 min) away from the upload time. */
    CAPTURE_TIME_MISMATCH,
    /** The same stored image (sha256) is attached to another work order. */
    DUPLICATE_PHOTO
}
