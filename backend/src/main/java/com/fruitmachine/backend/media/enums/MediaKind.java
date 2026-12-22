package com.fruitmachine.backend.media.enums;

/** What an image is for; decides the container (catalog = public, private = signed URLs) and the blob folder. */
public enum MediaKind {
    PRODUCT_IMAGE(true, "products"),
    MACHINE_IMAGE(true, "machines"),
    CUSTOMER_REPORT_PHOTO(false, "customer-reports"),
    WORK_ORDER_EVIDENCE(false, "work-orders");

    private final boolean catalog;
    private final String folder;

    MediaKind(boolean catalog, String folder) {
        this.catalog = catalog;
        this.folder = folder;
    }

    public boolean catalog() {
        return catalog;
    }

    public String folder() {
        return folder;
    }
}
