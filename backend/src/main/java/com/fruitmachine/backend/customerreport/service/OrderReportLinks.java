package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.common.exception.GoneException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.repository.OrderRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Issue #113: the public report link of one order: its token and how long it lives. */
@Component
@RequiredArgsConstructor
public class OrderReportLinks {
    public static final Duration VALID_FOR = Duration.ofDays(7);
    static final String EXPIRED = "Liên kết đã hết hạn, vui lòng liên hệ nhân viên hỗ trợ của máy.";
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{22,32}$");

    private final OrderRepository orders;
    private final Clock clock;

    public static Instant expiresAt(Order order) {
        return order.getCreatedAt().plus(VALID_FOR);
    }

    /** Unknown token: 404; more than 7 days after the order: 410. The state of the machine does not matter: the customer has paid there. */
    @Transactional(readOnly = true)
    public Order require(String token) {
        Order order = find(token).orElseThrow(() -> new ResourceNotFoundException("Report form not found"));
        requireValid(order);
        return order;
    }

    /** Also for orders from before the tokens, which are older than 7 days. */
    public void requireValid(Order order) {
        if (order.getReportToken() == null || !clock.instant().isBefore(expiresAt(order))) throw new GoneException(EXPIRED);
    }

    /** The machine's own report token: submissions of its orders share the hourly limit of the machine. */
    @Transactional(readOnly = true)
    public Optional<String> machineToken(String orderToken) {
        return find(orderToken).map(order -> order.getMachine().getReportToken());
    }

    private Optional<Order> find(String token) {
        return token == null || !TOKEN.matcher(token).matches() ? Optional.empty() : orders.findByReportToken(token);
    }
}
