package com.fruitmachine.backend.auth.mail;

import com.fruitmachine.backend.auth.config.PasswordResetProperties;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Issue #143: the mail transport and its executor. With MAIL_HOST: SMTP; without: a stub that logs only that an email was skipped (never the
 * address, the link or the token). The prod profile (staging included) refuses to start without MAIL_HOST or PASSWORD_RESET_URL.
 */
@Slf4j
@Configuration
@EnableAsync
@EnableConfigurationProperties({PasswordResetProperties.class, com.fruitmachine.backend.auth.config.LoginLimitProperties.class})
public class MailConfig {
    public static final String EXECUTOR = "mailExecutor";

    @Bean
    MailTransport mailTransport(@Value("${spring.mail.host:}") String host, ObjectProvider<JavaMailSender> sender, PasswordResetProperties properties,
            Environment environment) {
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        if (prod && (host.isBlank() || properties.url().isBlank()))
            throw new IllegalStateException("MAIL_HOST and PASSWORD_RESET_URL must be set in the prod profile (password reset emails)");
        if (host.isBlank() || sender.getIfAvailable() == null) {
            log.info("MAIL_HOST is not set: emails are not sent (stub)");
            return new MailTransport() {
                @Override
                public void send(String to, String subject, String text, String html) {
                    // Nothing leaves the backend; MailService logs the skip without the address or the content.
                }

                @Override
                public boolean stub() {
                    return true;
                }
            };
        }
        return new SmtpMailTransport(sender.getObject(), properties.mailFrom());
    }

    @Bean(name = EXECUTOR)
    Executor mailExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mail-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.initialize();
        return executor;
    }
}
