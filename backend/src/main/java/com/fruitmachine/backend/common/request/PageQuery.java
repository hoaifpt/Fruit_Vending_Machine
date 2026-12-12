package com.fruitmachine.backend.common.request;

import com.fruitmachine.backend.common.exception.BadRequestException;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * Issue #107, the list convention: {@code page} from 0, {@code size} 1 to 100, {@code sort} = "field" or "field,asc|desc" with the
 * endpoint's approved fields; anything else is 400. The tie-break keeps pages stable when the sorted field repeats.
 */
public final class PageQuery {
    public static final int MAX_SIZE = 100;

    private PageQuery() {
    }

    public static PageRequest of(int page, int size, String sort, String defaultSort, Set<String> fields, Sort tieBreak) {
        TimeRange.checkPage(page, size, MAX_SIZE);
        String[] parts = (sort == null ? defaultSort : sort).split(",", -1);
        String direction = parts.length == 2 ? parts[1].toLowerCase(Locale.ROOT) : "asc";
        if (parts.length > 2 || !fields.contains(parts[0]) || !(direction.equals("asc") || direction.equals("desc")))
            throw new BadRequestException("Invalid sort; use one of " + String.join(", ", fields.stream().sorted().toList()) + " and asc or desc");
        return PageRequest.of(page, size, Sort.by(Sort.Direction.fromString(direction), parts[0]).and(tieBreak));
    }
}
