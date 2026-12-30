package de.noizycologne.backend.discovery;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.util.List;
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
}
