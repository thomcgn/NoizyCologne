package de.noizycologne.backend.discovery;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static java.util.Objects.requireNonNull;

class DiscoveryBatchMergerTests {
    private DiscoveryBatchMerger.@NonNull Input input(String source,String id,String date,String text,String location,boolean official) {
        return new DiscoveryBatchMerger.Input(source,new EventExtractor.Event(id,"Neon Night","https://"+source+".example/event",List.of(requireNonNull(date)),text,"",location),true,official);
    }
    @Test void combinesSameDateAndVenueWithGenreAndTimeWithoutCountingAnAliasAsAnotherEvent() {
        var first=input("venue","id-a","2026-11-07","Party","MTC",true);
        var second=input("ticket","id-b","2026-11-07T23:00","Indie, Emo","MTC Cologne",false);
        var result=DiscoveryBatchMerger.merge(List.of(first,second),"MTC");
        assertThat(result).hasSize(1);var merged=requireNonNull(result.getFirst());
        assertThat(merged.primary().sourceId()).isEqualTo("venue");assertThat(merged.origins()).hasSize(2);
        assertThat(merged.event().evidence()).contains("Indie","Emo","https://venue.example/event","https://ticket.example/event");
        assertThat(merged.event().starts()).containsExactly("2026-11-07T23:00");
    }
    @Test void longPrimaryDescriptionDoesNotConsumeTheSupplementGenreEvidence() {
        var first=input("venue","id-a","2026-11-07","a".repeat(8000),"MTC",true);
        var second=input("ticket","id-b","2026-11-07","Emo, Indie DJs","MTC",false);
        var merged=requireNonNull(DiscoveryBatchMerger.merge(List.of(first,second),"MTC").getFirst());
        assertThat(merged.event().evidence()).contains("Emo, Indie DJs");
        assertThat(requireNonNull(merged.origins().getFirst()).event().evidence()).hasSize(8000);
    }
    @Test void mismatchedVenueOrUnscopedExternalListingCannotLendGenres() {
        var first=input("venue","id-a","2026-11-07","Party","MTC",true);
        assertThat(DiscoveryBatchMerger.merge(List.of(first,input("ticket","id-b","2026-11-07","Emo","Other Club",false)),"MTC")).hasSize(2);
        assertThat(DiscoveryBatchMerger.merge(List.of(first,input("ticket","id-b","2026-11-07","Emo","",false)),"MTC")).hasSize(2);
    }
    @Test void conflictingDaysAndTimesRemainExplicitlyUnverified() {
        var first=input("venue","same-id","2026-11-07T23:00","Party","MTC",true);
        for (@NonNull String date:List.<@NonNull String>of("2026-11-08T23:00","2026-11-07T22:00")) {
            var merged=requireNonNull(DiscoveryBatchMerger.merge(List.of(first,input("ticket","same-id",date,"Emo","MTC",false)),"MTC").getFirst());
            assertThat(EventVerification.assess(merged.event(),"MTC").status()).isEqualTo("CONFLICTING_DATA");
        }
    }
    @Test void differentStableOccurrencesRemainSeparateAndUnchangedSingletonDoesNotInventDetails() {
        var first=input("venue","id-a","2026-11-07","Party","MTC",true);
        var next=input("venue","id-b","2026-11-14","Party","MTC",true);
        assertThat(DiscoveryBatchMerger.merge(List.of(first,next),"MTC")).hasSize(2);
        assertThat(requireNonNull(DiscoveryBatchMerger.merge(List.of(first),"MTC").getFirst()).event().evidence()).isEqualTo("Party");
    }
    @Test void sameSourceIdentityKeepsConflictingDaysAndTimesTogetherInEitherOrder() {
        var first=input("venue","same-id","2026-12-04T23:00","Party","MTC",true);
        for (@NonNull String date:List.<@NonNull String>of("2026-12-05T23:00","2026-12-04T22:00")) {
            var second=input("venue","same-id",date,"Party","MTC",true);
            for(var order:List.of(List.of(first,second),List.of(second,first))) {
                var result=DiscoveryBatchMerger.merge(order,"MTC");
                assertThat(result).hasSize(1);
                var merged=requireNonNull(result.getFirst());
                assertThat(merged.origins()).hasSize(2);
                assertThat(merged.event().starts()).containsExactlyInAnyOrder("2026-12-04T23:00",date);
                assertThat(merged.event().state()).contains("SOURCE_CONFLICT");
                assertThat(EventVerification.assess(merged.event(),"MTC").status()).isEqualTo("CONFLICTING_DATA");
            }
        }
    }
    @Test void cancellationAndActiveObservationsRemainAnExplicitConflict() {
        var active=input("venue","same-id","2026-12-04","Party","MTC",true);
        var cancelled=new DiscoveryBatchMerger.Input("venue",new EventExtractor.Event("same-id","Neon Night",
            "https://venue.example/event",List.of("2026-12-04"),"Party","EventCancelled","MTC"),true,true);
        for(var order:List.of(List.of(active,cancelled),List.of(cancelled,active))) {
            var result=DiscoveryBatchMerger.merge(order,"MTC");
            assertThat(result).hasSize(1);
            var event=requireNonNull(result.getFirst()).event();
            assertThat(event.state()).contains("SOURCE_CONFLICT");
            assertThat(EventVerification.assess(event,"MTC").status()).isEqualTo("CONFLICTING_DATA");
            assertThat(EventLifecycle.signal(event)).isEqualTo("CANCELLED");
        }
    }
    @Test void repeatedEditionsDoNotMergeThroughASecondSourceObservation() {
        var first=input("venue","","2026-12-04","Party","MTC",true);
        var second=input("venue","","2026-12-11","Party","MTC",true);
        var ticket=input("ticket","","2026-12-04","Party","MTC",true);
        for(var order:List.of(List.of(first,second,ticket),List.of(first,ticket,second),List.of(ticket,second,first))) {
            var result=DiscoveryBatchMerger.merge(order,"MTC");
            assertThat(result).hasSize(2);
            for(var item:result) assertThat(item.event().starts()).hasSize(1);
        }
    }

    @Test void exactTimedProgrammeObservationsMergeDespiteVerificationConflict() {
        var listing=new EventExtractor.Event("", "Kinky Circus","https://club.example/events",
            List.of("2027-01-09T20:45:00Z"),"Party","SOURCE_CONFLICT","Club Bahnhof Ehrenfeld");
        var detail=new EventExtractor.Event("https://www.club.example/events/12170","Kinky Circus","https://www.club.example/events/12170",
            List.of("2027-01-09T21:45"),"Party","","Club Bahnhof Ehrenfeld");
        var first=new DiscoveryBatchMerger.Input("listing",listing,true,true);
        var second=new DiscoveryBatchMerger.Input("detail",detail,true,true);
        for(var order:List.of(List.of(first,second),List.of(second,first))) {
            var result=DiscoveryBatchMerger.merge(order,"Club Bahnhof Ehrenfeld");
            assertThat(result).hasSize(1);
            var merged=requireNonNull(result.getFirst());
            assertThat(merged.origins()).hasSize(2);
            assertThat(merged.event().starts()).containsExactly("2027-01-09T21:45");
            assertThat(merged.event().state()).contains("SOURCE_CONFLICT");
        }
        var elsewhere=new EventExtractor.Event("another",detail.title(),"https://club.example/events/other",
            detail.starts(),"Party","","Second Hall");
        var later=new EventExtractor.Event("later",detail.title(),detail.url(),List.of("2027-01-09T23:00"),"Party","",detail.location());
        assertThat(DiscoveryBatchMerger.sameExactOccurrence(listing,elsewhere)).isFalse();
        assertThat(DiscoveryBatchMerger.sameExactOccurrence(listing,later)).isFalse();
        assertThat(DiscoveryBatchMerger.sameExactOccurrence(listing,detail)).isTrue();
    }

    @Test void listingAndDetailOfSharedProgrammeKeepStableIdentityEvenForDifferentHall() {
        String url="https://club.example/events/12175/small-things";
        var listing=new EventExtractor.Event(url,"Small Things",url,List.of("2027-01-08T23:00"),"Party","","Second Hall");
        var detail=new EventExtractor.Event("","Small Things",url,List.of("2027-01-08T22:00:00Z"),"Party","","Second Hall");
        var distinct=new EventExtractor.Event("other","Herz an Herz","https://club.example/events/12080",
            List.of("2027-01-08T23:00"),"Party","","Club Bahnhof Ehrenfeld");
        var first=new DiscoveryBatchMerger.Input("listing",listing,true,true);
        var second=new DiscoveryBatchMerger.Input("detail",detail,true,true);
        var other=new DiscoveryBatchMerger.Input("listing",distinct,true,true);
        for(var order:List.of(List.of(first,second,other),List.of(second,first,other))) {
            var result=DiscoveryBatchMerger.merge(order,"Club Bahnhof Ehrenfeld");
            assertThat(result).hasSize(2);
            var merged=requireNonNull(result.stream().filter(item -> item.event().title().equals("Small Things")).findFirst().orElseThrow());
            assertThat(merged.event().identity()).isEqualTo(url);
            assertThat(merged.origins()).hasSize(2);
            assertThat(merged.event().state()).doesNotContain("SOURCE_CONFLICT","SOURCE_LOCATION_CONFLICT");
            assertThat(EventVerification.assess(merged.event(),"Club Bahnhof Ehrenfeld").reasons())
                .containsExactly("Veranstaltungsort laut Quelle: „Second Hall“; zugeordnete Location: „Club Bahnhof Ehrenfeld“");
            assertThat(EventVerification.assess(merged.event(),"Second Hall").sufficient()).isTrue();
        }
    }

    @Test void genuinelyDifferentHallReportsForSameIdentityStillNeedReview() {
        var url="https://club.example/events/100";
        var first=new EventExtractor.Event(url,"Party",url,List.of("2027-01-08T23:00"),"Party","","Hall A");
        var second=new EventExtractor.Event(url,"Party",url,first.starts(),"Party","","Hall B");
        var merged=requireNonNull(DiscoveryBatchMerger.merge(List.of(
            new DiscoveryBatchMerger.Input("listing",first,true,true),
            new DiscoveryBatchMerger.Input("detail",second,true,true)),"Hall A").getFirst());
        assertThat(EventVerification.assess(merged.event(),"Hall A").reasons())
            .containsExactly("Quellenbefunde nennen unterschiedliche Veranstaltungsorte");
    }

    @Test void sameWebsiteWithoutDetailReferenceOrPlaceDoesNotProveOccurrence() {
        var address=new EventPlace("Köln","DE","Example Street 65","50825","",null,null,false);
        var page=new EventExtractor.Event("","Artist","https://club.example/events",List.of("2027-01-08T23:00"),"","","");
        var detail=new EventExtractor.Event("https://club.example/events/100","Artist","https://club.example/events/100",
            page.starts(),"","","",address);
        assertThat(DiscoveryBatchMerger.sameExactOccurrence(page,detail)).isFalse();
        var corroborated=new EventExtractor.Event("",page.title(),page.url(),page.starts(),"","","",address);
        assertThat(DiscoveryBatchMerger.sameExactOccurrence(corroborated,detail)).isTrue();
    }

    @Test void officialProgrammeHallLabelsAreInformativeButDateConflictsRemainBlocking() {
        var url="https://www.club.example/events/100";
        var first=new EventExtractor.Event(url,"Party",url,List.of("2027-01-08T23:00"),"Party","","Hall A");
        var second=new EventExtractor.Event(url,"Party",url,first.starts(),"Party","","Hall B");
        var merged=requireNonNull(DiscoveryBatchMerger.merge(List.of(
            new DiscoveryBatchMerger.Input("listing",first,true,true),
            new DiscoveryBatchMerger.Input("detail",second,true,true)),"Club").getFirst());
        assertThat(SafeUrls.ownsProgramme("https://club.example/",url)).isTrue();
        assertThat(SafeUrls.ownsProgramme("https://club.example/","https://club.example.other.example/events/100")).isFalse();
        assertThat(EventVerification.assess(merged.event(),"Club",true).sufficient()).isTrue();
        assertThat(EventVerification.assess(merged.event(),"Club",false).conflicting()).isTrue();
        var conflicting=new EventExtractor.Event(url,"Party",url,List.of("2027-01-08T23:00","2027-01-08T22:00"),"Party","","Hall B");
        assertThat(EventVerification.assess(conflicting,"Club",true).conflicting()).isTrue();
        assertThat(EventChangeMonitor.classify(first,second,false,true)).isNull();
        assertThat(EventChangeMonitor.classify(first,conflicting,false,true)).isEqualTo("CONFLICTING_SOURCES");
    }

}
