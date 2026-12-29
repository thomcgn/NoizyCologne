package de.noizycologne.backend.discovery;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Start-day boundary for discovery, independent of source format and time of day. */
@Component
public class DiscoveryDatePolicy {
    private static final ZoneId BERLIN=ZoneId.of("Europe/Berlin");
    private final Clock clock;
    public DiscoveryDatePolicy() { this(Clock.systemUTC()); }
    DiscoveryDatePolicy(Clock clock) { this.clock=Objects.requireNonNull(clock); }

    public LocalDate today() { return LocalDate.now(clock.withZone(BERLIN)); }

    /** Ignore only events for which every possible start day is known and in the past. */
    public static boolean past(EventExtractor.Event event,LocalDate scanDay) {
        return !event.starts().isEmpty() && event.starts().stream().map(EventNormalizer::date)
            .allMatch(day -> day!=null && day.isBefore(scanDay));
    }
}
