package de.noizycologne.backend.discovery;

import de.noizycologne.backend.discovery.external.ExternalCalendarParser;
import de.noizycologne.backend.venue.Venue;
import de.noizycologne.backend.venue.VenueRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class EventCalendarAppAdapterTests {
    private static final @NonNull URI SOURCE=Objects.requireNonNull(URI.create(
        "https://api.eventcalendarapp.com/events?id=123&widgetUuid=00000000-0000-4000-8000-000000000001"));
    // Synthetic response based on the observed widget schema; no live dependency.
    private static final @NonNull String EVENT="""
        {"calendar_id":42,"uuid":"99","ecaRepeatId":"r1","summary":"Alternative Party",
        "description":"<p>Rock &amp; Indie</p><p>Ab 22 Uhr</p>",
        "eventShortDescription":"Alternative","utcStartTime":1798232400,
        "timezoneStart":"2026-12-25T22:00:00","timezone":"Europe/Berlin",
        "isAllDayEvent":false,"thumbnail":"https://images.example.org/flyer.png",
        "image":"https://images.example.org/large.jpg"}
        """;

    private static @NonNull String feed(String entries) {
        return "{\"pages\":{\"current\":1,\"total\":1},\"errors\":[],\"events\":["+entries+"]}";
    }

    @Test void publicWidgetResponseNormalizesDateIdentityDescriptionAndImageReferences() {
        var parsed=EventCalendarAppAdapter.parse(feed(EVENT),SOURCE);
        assertThat(parsed.extraction().complete()).isTrue();
        assertThat(parsed.extraction().status()).isEqualTo("EVENTS_FOUND");
        assertThat(parsed.diagnostics()).isEmpty();
        assertThat(parsed.extraction().events()).singleElement().satisfies(event -> {
            assertThat(event.identity()).isEqualTo("eca:42:99:r1");
            assertThat(event.title()).isEqualTo("Alternative Party");
            assertThat(EventNormalizer.date(event.starts().getFirst())).isEqualTo(LocalDate.of(2026,12,25));
            assertThat(EventNormalizer.time(event.starts().getFirst())).isEqualTo(LocalTime.of(22,0));
            assertThat(event.evidence()).contains("Rock & Indie","https://images.example.org/flyer.png","https://images.example.org/large.jpg");
            assertThat(EventVerification.assess(event,"").sufficient()).isTrue();
            assertThat(EventVerification.assess(event,"").startTimes()).containsExactly("22:00");
        });
        assertThat(new EventExtractor().extract(new EventPageFetcher.Page(SOURCE,feed(EVENT),"application/json"),
            EventExtractor.Profile.defaults())).isEqualTo(parsed.extraction());
        assertThat(ExternalCalendarParser.parse("JSON",feed(EVENT),SOURCE).extraction()).isEqualTo(parsed.extraction());
    }

    @Test void historicalWidgetEntriesCannotCrowdOutUpcomingEvents() {
        String old=EVENT.replace("1798232400","1648328400")
            .replace("2026-12-25T22:00:00","2022-03-26T22:00:00");
        String body=feed((old+",").repeat(250)+EVENT);
        var parsed=EventCalendarAppAdapter.parse(body,SOURCE,LocalDate.of(2026,12,25));
        assertThat(parsed.extraction().events()).hasSize(200);
        assertThat(Objects.requireNonNull(parsed.extraction().events().getFirst()).starts()).containsExactly("2026-12-25T21:00:00Z");
        assertThat(parsed.extraction().complete()).isFalse();
    }

    @Test void contradictoryDescriptionAndUtcTimeCannotBeVerified() {
        for (String eventBody:new String[] {EVENT.replace("Ab 22 Uhr","Ab 14 Uhr"),
                EVENT.replace("2026-12-25T22:00:00","2026-12-25T14:00:00")}) {
            var parsed=EventCalendarAppAdapter.parse(feed(eventBody),SOURCE);
            assertThat(parsed.extraction().events()).singleElement().satisfies(event -> {
                var verification=EventVerification.assess(event,"");
                assertThat(verification.status()).isEqualTo("CONFLICTING_DATA");
                assertThat(verification.startTimes()).containsExactly("14:00","22:00");
                assertThat(event.starts()).hasSize(2);
            });
        }
    }

    @Test void subeventTimeIsNotMistakenForThePartyStart() {
        var parsed=EventCalendarAppAdapter.parse(feed(EVENT.replace("Ab 22 Uhr","Drag Show ab 23:30 Uhr")),SOURCE);
        assertThat(parsed.extraction().events()).singleElement().satisfies(event ->
            {
                var verification=EventVerification.assess(event,"");
                assertThat(verification.sufficient()).isTrue();
                assertThat(verification.startTimes()).containsExactly("22:00");
            });
    }

    @Test void summerTimeAndAllDayRemainDistinctFromMidnight() {
        var summer=EVENT.replace("1798232400","1787688000").replace("2026-12-25T22:00:00","2026-08-25T22:00:00");
        assertThat(EventCalendarAppAdapter.parse(feed(summer),SOURCE).extraction().events()).singleElement().satisfies(event ->
            assertThat(EventVerification.assess(event,"").startTimes()).containsExactly("22:00"));
        assertThat(EventCalendarAppAdapter.parse(feed(EVENT.replace("\"isAllDayEvent\":false","\"isAllDayEvent\":true")),SOURCE)
            .extraction().events()).singleElement().satisfies(event -> assertThat(EventVerification.assess(event,"").startTimes()).isEmpty());
    }

    @Test void foreignOrUnsafeSourcesAndImageReferencesDoNotBecomeTrusted() {
        assertThat(EventCalendarAppAdapter.supports(URI.create("https://api.eventcalendarapp.com.attacker.example/events"))).isFalse();
        assertThat(EventCalendarAppAdapter.supports(URI.create("https://api.eventcalendarapp.com/settings"))).isFalse();
        var parsed=EventCalendarAppAdapter.parse(feed(EVENT.replace("https://images.example.org/flyer.png","http://127.0.0.1/private")),SOURCE);
        assertThat(parsed.extraction().events()).singleElement().satisfies(event ->
            assertThat(event.evidence()).doesNotContain("127.0.0.1"));
    }

    @Test void separateOccurrenceIdsAndConcertPolicyAreRetained() {
        var parsed=EventCalendarAppAdapter.parse(feed(EVENT+","+EVENT.replace("r1","r2").replace("Alternative Party","Live Konzert")),SOURCE);
        assertThat(parsed.extraction().events()).extracting(EventExtractor.Event::identity).containsExactly("eca:42:99:r1","eca:42:99:r2");
        assertThat(EventCalendarAppAdapter.parse(feed(EVENT.replace("Alternative Party","Live Konzert")),SOURCE)
            .extraction().status()).isEqualTo("EXCLUDED_CONCERTS");
    }

    @Test void partialResponsesAndInvalidRowsNeverConfirmAnEmptyCalendar() {
        for (String body:new String[] {feed("").replace("\"total\":1","\"total\":2"),
                feed("").replace("\"errors\":[]","\"errors\":[\"failed\"]"), "{\"events\":[]}", feed("{}"), "<html>error</html>"}) {
            var parsed=EventCalendarAppAdapter.parse(body,SOURCE);
            assertThat(parsed.extraction().complete()).isFalse();
            assertThat(parsed.extraction().status()).isEqualTo("UNINTERPRETABLE");
        }
        assertThat(EventCalendarAppAdapter.parse(feed(""),SOURCE).extraction().status()).isEqualTo("NO_EVENTS");
        assertThat(EventCalendarAppAdapter.parse(feed(EVENT+",{}"),SOURCE).extraction().status()).isEqualTo("PARTIAL_FAILURE");
    }

    @Test void publicWidgetSourceUsesExistingHttpDiscoveryWithoutLaunchingChromium() throws Exception {
        var fetcher=mock(EventPageFetcher.class);
        var browser=mock(BrowserPageRenderer.class);
        var genres=mock(DiscoveryGenreFilter.class);
        when(genres.terms()).thenReturn(Set.of("Indie"));
        when(fetcher.robotsAllowed(any(),any())).thenReturn(true);
        when(fetcher.fetch(SOURCE)).thenReturn(new EventPageFetcher.Page(SOURCE,feed(EVENT),"application/json"));
        var service=new VenueSourceDiscoveryService(fetcher,new EventExtractor(),genres,null,null,browser);
        assertThat(service.discover(SOURCE.toString(),EventExtractor.Profile.defaults())).singleElement().satisfies(found -> {
            assertThat(found.fetchMethod()).isEqualTo("HTTP");
            assertThat(found.extraction().events()).hasSize(1);
        });
        verifyNoInteractions(browser);
        when(fetcher.robotsAllowed(any(),any())).thenReturn(false);
        assertThat(service.discover(SOURCE.toString(),EventExtractor.Profile.defaults())).singleElement().satisfies(found ->
            assertThat(found.extraction().status()).isEqualTo("ROBOTS_BLOCKED"));
        verify(fetcher,times(1)).fetch(SOURCE);
        verifyNoInteractions(browser);
    }

    @Test void locationPreviewUsesEnteredOrSavedWidgetInsteadOfWixHomepage() throws Exception {
        String website="https://club.example/";
        var fetcher=mock(EventPageFetcher.class);
        var browser=mock(BrowserPageRenderer.class);
        var genres=mock(DiscoveryGenreFilter.class);
        when(genres.terms()).thenReturn(Set.of("Indie"));
        when(fetcher.robotsAllowed(any(),any())).thenReturn(true);
        when(fetcher.fetch(SOURCE)).thenReturn(new EventPageFetcher.Page(SOURCE,feed(EVENT),"application/json"));
        var discovery=new VenueSourceDiscoveryService(fetcher,new EventExtractor(),genres,null,null,browser);
        var evaluation=mock(DiscoveryEvaluationService.class);
        when(evaluation.rules()).thenReturn(new DiscoveryEvaluationService.Rules(List.of(),Map.of(),Set.of("Indie")));
        var store=mock(DiscoveryStore.class);
        var jdbc=mock(JdbcTemplate.class);
        when(store.jdbc()).thenReturn(jdbc);
        var venues=mock(VenueRepository.class);
        var venue=new Venue("Club","");
        venue.configureDiscovery(website,"https://club.example/about",true);
        when(venues.findById("club")).thenAnswer(invocation -> Optional.of(venue));
        when(jdbc.queryForList("""
            SELECT url,item_selector,title_selector,date_selector FROM discovery_sources
            WHERE venue_id=? AND is_seed=true AND enabled=true AND deleted_at IS NULL
            ORDER BY priority,url LIMIT 8
            ""","club")).thenReturn(List.of(Map.of("url",SOURCE.toString())));
        var onboarding=new DiscoveryOnboardingService(discovery,evaluation,store,venues);
        for (var report:List.of(onboarding.preview(website,SOURCE.toString(),null),
                onboarding.preview(website,"https://club.example/about","club"))) {
            assertThat(report.websiteUrl()).isEqualTo(website);
            assertThat(report.eventCount()).isEqualTo(1);
            assertThat(report.partyCount()).isEqualTo(1);
            assertThat(report.incomplete()).isFalse();
            assertThat(report.sources()).singleElement().satisfies(found -> assertThat(found.url()).isEqualTo(SOURCE));
        }
        verify(fetcher,times(2)).fetch(SOURCE);
        verifyNoInteractions(browser);
        verify(store,never()).source(anyString(),anyString(),anyString(),anyBoolean());
    }

    @Test void ordinaryProgrammeUrlIsAlsoUsedByLocationPreview() throws Exception {
        var discovery=mock(VenueSourceDiscoveryService.class);
        var evaluation=mock(DiscoveryEvaluationService.class);
        when(evaluation.rules()).thenReturn(new DiscoveryEvaluationService.Rules(List.of(),Map.of(),Set.of()));
        var onboarding=new DiscoveryOnboardingService(discovery,evaluation,mock(DiscoveryStore.class),mock(VenueRepository.class));
        String website="https://club.example/",programme="https://club.example/party";
        when(discovery.discover(eq(programme),any())).thenReturn(List.of(
            new VenueSourceDiscoveryService.Found(URI.create(programme),new EventExtractor.Extraction(List.of(),"NO_EVENTS",true))));
        var report=onboarding.preview(website,programme,null);
        assertThat(report.websiteUrl()).isEqualTo(website);
        assertThat(report.incomplete()).isFalse();
        verify(discovery).discover(eq(programme),any());
        verifyNoMoreInteractions(discovery);
    }
}
