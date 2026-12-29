package de.noizycologne.backend.discovery;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DiscoveryDatePolicyTests {
    private final DiscoveryDatePolicy dates=new DiscoveryDatePolicy(Clock.fixed(Instant.parse("2026-12-19T23:30:00Z"),ZoneOffset.UTC));

    private static EventExtractor.Event event(List<@NonNull String> starts) {
        return new EventExtractor.Event("id","Party","https://example.org/party",starts,"","","");
    }

    @Test void berlinDayRatherThanUtcOrCurrentHourControlsEligibility() {
        var day=dates.today();
        assertThat(day).isEqualTo(LocalDate.of(2026,12,20));
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-19T23:30:00+01:00")),day)).isTrue();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-19T23:15:00Z")),day)).isFalse();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-20T00:01")),day)).isFalse();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-21")),day)).isFalse();
    }

    @Test void unknownAndConflictingDaysRemainReviewable() {
        var day=dates.today();
        assertThat(DiscoveryDatePolicy.past(event(List.of()),day)).isFalse();
        assertThat(DiscoveryDatePolicy.past(event(List.of("unbekannt")),day)).isFalse();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-18","2026-12-19")),day)).isTrue();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-18","2026-12-21")),day)).isFalse();
        assertThat(DiscoveryDatePolicy.past(event(List.of("2026-12-18T22:00","2026-12-18T23:00")),day)).isTrue();
    }
}
