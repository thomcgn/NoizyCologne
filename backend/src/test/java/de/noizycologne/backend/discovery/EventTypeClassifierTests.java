package de.noizycologne.backend.discovery;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.util.List;
import java.util.Map;
import static java.util.Objects.requireNonNull;
import static de.noizycologne.backend.discovery.EventTypeClassifier.Type.*;
import static org.assertj.core.api.Assertions.assertThat;

class EventTypeClassifierTests {
    @Test void categoryAndTextAreIndependentOfVenue() {
        assertThat(EventTypeClassifier.classify("Black Celebration","Depeche Mode, 22 Uhr",List.of("Party"),false).type()).isEqualTo(PARTY);
        assertThat(EventTypeClassifier.classify("Black Celebration","Depeche Mode, 22 Uhr",List.of("Konzert"),true).type()).isEqualTo(CONCERT);
        assertThat(EventTypeClassifier.classify("Black Celebration","Depeche Mode, 22 Uhr",List.of("MusicEvent"),false).type()).isEqualTo(UNKNOWN);
        assertThat(EventTypeClassifier.classify("Black Celebration","Depeche Mode, 22 Uhr",List.of(),true).type()).isEqualTo(PARTY);
        assertThat(EventTypeClassifier.classify("Black Celebration","",List.of("Workshop"),false).type()).isEqualTo(OTHER);
    }

    @Test void contradictoryAndCombinedEventsRequireReview() {
        assertThat(EventTypeClassifier.classify("Black Celebration","",List.of("Party","Concert"),true).type()).isEqualTo(CONFLICTING);
        assertThat(EventTypeClassifier.classify("Rockkonzert","",List.of("Party"),false).type()).isEqualTo(CONFLICTING);
        assertThat(EventTypeClassifier.classify("Konzert & Party","",List.of(),false).type()).isEqualTo(HYBRID);
        assertThat(EventTypeClassifier.classify("Indie Party","Dies ist ein Konzert",List.of("Party"),false).type()).isEqualTo(CONFLICTING);
        assertThat(EventTypeClassifier.classify("Indie Party","Klassisches Konzert",List.of(),false).type()).isEqualTo(CONFLICTING);
    }

    @Test void aftershowAndConcertAreDifferentOccurrences() {
        assertThat(EventTypeClassifier.classify("Aftershowparty nach dem Konzert","DJs",List.of(),false).type()).isEqualTo(PARTY);
        assertThat(EventTypeClassifier.classify("Live Konzert mit anschließender Aftershowparty","",List.of(),false).type()).isEqualTo(CONCERT);
        assertThat(EventTypeClassifier.classify("Indie Party","Indie Konzert mit DJs und anschließender Party",List.of(),true).type()).isEqualTo(CONCERT);
        assertThat(EventTypeClassifier.classify("Indie Party","Kein Konzert; DJ Set",List.of(),false).type()).isEqualTo(PARTY);
        assertThat(EventTypeClassifier.classify("Aftershowparty","",List.of("Concert"),false).type()).isEqualTo(CONFLICTING);
        assertThat(EventTypeClassifier.classify("Black Celebration","https://club.example/konzert/123",List.of(),false).type()).isEqualTo(UNKNOWN);
    }

    @Test void twoDifferentHtmlLayoutsAndCalendarFeedCarryScopedCategories() {
        var extractor=new EventExtractor();
        var profile=EventExtractor.Profile.defaults();
        var uri=URI.create("https://club.example/events");
        var html=extractor.extract(new EventPageFetcher.Page(uri,
            "<article><h2>Black Celebration</h2><time datetime='2027-01-09T22:00'></time><div>Party</div></article>"
            +"<article><h2>Another Night</h2><time datetime='2027-01-10T20:00'></time><span itemprop='category'>Konzert</span></article>","text/html"),profile);
        assertThat(html.events()).hasSize(2);
        assertThat(html.events()).extracting(EventExtractor.Event::sourceCategories).containsExactly(List.of("party"),List.of("konzert"));
        var changed=extractor.extract(new EventPageFetcher.Page(uri,
            "<article><h3>Black Celebration</h3><time datetime='2027-01-09T22:00'></time><p data-category='Party'>Dancefloor</p></article>","text/html"),profile);
        assertThat(changed.events()).hasSize(1);
        assertThat(changed.events()).allMatch(event -> PartyOnlyPolicy.classify(event,false).type()==PARTY);
        var feed=extractor.extract(new EventPageFetcher.Page(uri,
            "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:1\nSUMMARY:Black Celebration\nDTSTART:20270109\nCATEGORIES:Party\nEND:VEVENT\nEND:VCALENDAR","text/calendar"),profile);
        assertThat(feed.events()).hasSize(1);
        assertThat(feed.events()).allMatch(event -> PartyOnlyPolicy.classify(event,false).type()==PARTY);
    }
    @Test void plainDateAndExplicitCategoryAreRetainedFromProgrammeCards() {
        var extractor=new EventExtractor();
        var page=new EventPageFetcher.Page(URI.create("https://club.example/events"),"""
            <main><div><h2>Kategorie</h2><button>Konzert</button><button>Party</button></div>
              <article><a href="/events/1"><img alt="Rokko Weissensee"></a>
                <div><div><div>10.04.2027 - CBE</div><div>Konzert</div></div>
                  <h2>Rokko Weissensee</h2><a href="/events/1">Zum Event</a></div>
              </article>
              <article><a href="/events/2"><img alt="Black Celebration"></a>
                <div><div><div>10.04.2027 - CBE</div><div>Party</div></div>
                  <h2>Black Celebration</h2><a href="/events/2">Zum Event</a></div>
              </article>
            </main>
            ""","text/html");
        var events=extractor.extract(page,EventExtractor.Profile.defaults()).events();
        assertThat(events).hasSize(2);
        var concert=requireNonNull(events.getFirst());
        var party=requireNonNull(events.getLast());
        assertThat(concert.starts()).containsExactly("2027-04-10");
        assertThat(concert.sourceCategories()).containsExactly("konzert");
        assertThat(new EventMatcher().match(concert,"Club",List.of(),Map.of(),List.of(),true).status()).isEqualTo("IGNORED");
        assertThat(party.sourceCategories()).containsExactly("party");
        assertThat(PartyOnlyPolicy.classify(party,false).type()).isEqualTo(PARTY);
    }

    @Test void genericJsonLdEventInheritsOnlyItsOwnVisibleCategory() {
        var extractor=new EventExtractor();
        var url=URI.create("https://club.example/events/1");
        var page=new EventPageFetcher.Page(url,"""
            <header><nav><h1>Club Bahnhof Ehrenfeld</h1></nav></header>
            <main><article>
              <div><div>10.04.2027 - CBE</div><h1><span>Rokko Weissensee</span></h1><div>Konzert</div></div>
              <a href="https://tickets.example/1">Tickets kaufen</a>
              <h3>Event Infos</h3><table><tr><td>Datum</td><td>10.04.2027</td></tr><tr><td>Einlass</td><td>19:00</td></tr></table>
            </article></main>
            <aside><div>Party</div><a href="/events/2">Andere Party</a></aside>
            <script type="application/ld+json">
             {"@type":"Event","name":" Rokko Weissensee ","startDate":"2027-04-10T17:00:00.000Z",
              "location":{"@type":"Place","name":"Club Bahnhof Ehrenfeld"}}
            </script>
            ""","text/html");
        var events=extractor.extractDetail(page,EventExtractor.Profile.defaults()).events();
        assertThat(events).hasSize(1);
        var event=requireNonNull(events.getFirst());
        assertThat(event.sourceCategories()).containsExactly("konzert");
        assertThat(event.starts()).containsExactly("2027-04-10T19:00");
        assertThat(event.location()).isEqualTo("Club Bahnhof Ehrenfeld");
        assertThat(new EventMatcher().match(event,"Clubbahnhof Ehrenfeld",List.of(),Map.of(),List.of(),true).status()).isEqualTo("IGNORED");
        assertThat(EventVerification.assess(event,"Clubbahnhof Ehrenfeld").conflicting()).isFalse();
        assertThat(EventVerification.assess(event,"YUCA").conflicting()).isTrue();
    }
}
