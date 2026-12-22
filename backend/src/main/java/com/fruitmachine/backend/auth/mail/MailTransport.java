package com.fruitmachine.backend.auth.mail;

/** Issue #143: how an email leaves the backend (SMTP, or a stub that sends nothing). */
public interface MailTransport {
    void send(String to, String subject, String text, String html);

    /** True when nothing is really sent (no MAIL_HOST): the caller logs that the email was skipped. */
    default boolean stub() {
        return false;
    }
}
