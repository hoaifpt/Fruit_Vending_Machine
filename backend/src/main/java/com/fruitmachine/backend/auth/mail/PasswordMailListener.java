package com.fruitmachine.backend.auth.mail;

import com.fruitmachine.backend.auth.config.PasswordResetProperties;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.HtmlUtils;

/**
 * Issue #143: sends the password emails after the commit, on the mail executor; a failure is logged with the user id only (never the address,
 * the link or the token) and never changes the HTTP answer. Vietnamese plain text and simple HTML, no tracking.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PasswordMailListener {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    private final MailTransport transport;
    private final PasswordResetProperties properties;
    private final BusinessCalendar calendar;

    @Async(MailConfig.EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(PasswordMailEvent event) {
        String subject;
        String text;
        String html;
        if (event.kind() == PasswordMailEvent.Kind.RESET_LINK) {
            String link = properties.url() + (properties.url().contains("?") ? "&" : "?") + "token=" + event.token();
            long minutes = properties.lifetime().toMinutes();
            subject = "Đặt lại mật khẩu FreshVend";
            text = "Xin chào,\n\nBạn (hoặc ai đó) vừa yêu cầu đặt lại mật khẩu tài khoản FreshVend. Mở liên kết sau để đặt mật khẩu mới (hiệu lực "
                    + minutes + " phút, dùng một lần):\n\n" + link + "\n\nNếu bạn không yêu cầu, hãy bỏ qua email này; mật khẩu của bạn không đổi.\n\nFreshVend";
            html = "<p>Xin chào,</p><p>Bạn (hoặc ai đó) vừa yêu cầu đặt lại mật khẩu tài khoản FreshVend.</p><p><a href=\"" + HtmlUtils.htmlEscape(link)
                    + "\">Đặt mật khẩu mới</a> (hiệu lực " + minutes + " phút, dùng một lần).</p>"
                    + "<p>Nếu bạn không yêu cầu, hãy bỏ qua email này; mật khẩu của bạn không đổi.</p><p>FreshVend</p>";
        } else if (event.kind() == PasswordMailEvent.Kind.ADMIN_RESET_LINK) {
            String link = properties.url() + (properties.url().contains("?") ? "&" : "?") + "token=" + event.token();
            String until = TIME.withZone(calendar.zone()).format(event.at());
            subject = "Quản trị viên đã yêu cầu đặt lại mật khẩu";
            text = "Xin chào,\n\nQuản trị viên FreshVend đã yêu cầu đặt lại mật khẩu tài khoản của bạn. Mở liên kết sau để đặt mật khẩu mới (hiệu lực đến "
                    + until + ", dùng một lần):\n\n" + link + "\n\nMọi phiên đăng nhập của bạn đã bị đăng xuất.\n\nFreshVend";
            html = "<p>Xin chào,</p><p>Quản trị viên FreshVend đã yêu cầu đặt lại mật khẩu tài khoản của bạn.</p><p><a href=\"" + HtmlUtils.htmlEscape(link)
                    + "\">Đặt mật khẩu mới</a> (hiệu lực đến " + until + ", dùng một lần).</p><p>Mọi phiên đăng nhập của bạn đã bị đăng xuất.</p><p>FreshVend</p>";
        } else if (event.kind() == PasswordMailEvent.Kind.ADMIN_TEMPORARY) {
            String when = TIME.withZone(calendar.zone()).format(event.at());
            subject = "Mật khẩu của bạn đã được quản trị viên đặt lại";
            text = "Xin chào,\n\nQuản trị viên FreshVend đã đặt lại mật khẩu tài khoản của bạn lúc " + when + " (giờ Việt Nam). Hãy hỏi quản trị viên mật khẩu "
                    + "tạm thời và đổi mật khẩu ngay khi đăng nhập. Mọi phiên đăng nhập khác đã bị đăng xuất.\n\nFreshVend";
            html = "<p>Xin chào,</p><p>Quản trị viên FreshVend đã đặt lại mật khẩu tài khoản của bạn lúc " + when + " (giờ Việt Nam). Hãy hỏi quản trị viên "
                    + "mật khẩu tạm thời và đổi mật khẩu ngay khi đăng nhập. Mọi phiên đăng nhập khác đã bị đăng xuất.</p><p>FreshVend</p>";
        } else {
            String when = TIME.withZone(calendar.zone()).format(event.at());
            subject = "Mật khẩu FreshVend đã được đổi";
            text = "Xin chào,\n\nMật khẩu tài khoản FreshVend của bạn đã được đổi lúc " + when + " (giờ Việt Nam). Mọi phiên đăng nhập khác đã bị đăng xuất.\n\n"
                    + "Nếu không phải bạn, hãy liên hệ ngay quản trị viên.\n\nFreshVend";
            html = "<p>Xin chào,</p><p>Mật khẩu tài khoản FreshVend của bạn đã được đổi lúc " + when + " (giờ Việt Nam). Mọi phiên đăng nhập khác đã bị đăng xuất.</p>"
                    + "<p>Nếu không phải bạn, hãy liên hệ ngay quản trị viên.</p><p>FreshVend</p>";
        }
        try {
            if (transport.stub()) {
                log.info("Email \"{}\" for user {} not sent: MAIL_HOST is not set", subject, event.userId());
                return;
            }
            transport.send(event.email(), subject, text, html);
            log.info("Email \"{}\" sent to user {}", subject, event.userId());
        } catch (RuntimeException ex) {
            log.error("Email \"{}\" to user {} could not be sent: {}", subject, event.userId(), ex.getClass().getSimpleName());
        }
    }
}
