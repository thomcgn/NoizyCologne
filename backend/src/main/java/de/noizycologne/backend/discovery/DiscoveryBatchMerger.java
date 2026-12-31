package de.noizycologne.backend.discovery;

import org.jspecify.annotations.NonNull;
import java.util.*;

/** Merge only scoped occurrences; keep original source observations for auditing. */
final class DiscoveryBatchMerger {
    record Input(String sourceId,EventExtractor.@NonNull Event event,boolean approved,boolean official) { }
    record Merged(Input primary,EventExtractor.@NonNull Event event,List<@NonNull Input> origins) { }
    private DiscoveryBatchMerger() { }
    static List<@NonNull Merged> merge(List<@NonNull Input> inputs,String venue) {
        Map<String,Set<java.time.LocalDate>> listedDays=new HashMap<>();
        for(var input:inputs) {
            var day=EventChangeMonitor.date(input.event());
            if(day!=null) listedDays.computeIfAbsent(seriesKey(input),key -> new HashSet<>()).add(day);
        }
        Set<String> repeating=new HashSet<>();
        listedDays.forEach((key,days) -> {if(days.size()>1) repeating.add(key);});
        List<List<@NonNull Input>> groups=new ArrayList<>();
        for (var input:inputs) {
            var related=groups.stream().filter(group -> group.stream().noneMatch(other -> separateEditions(input,other,repeating))
                && group.stream().anyMatch(other -> related(input,other,venue,repeating))).toList();
            List<@NonNull Input> group=new ArrayList<>();
            for (var previous:related) {group.addAll(previous);groups.remove(previous);}
            group.add(input);
            groups.add(group);
        }
        List<@NonNull Merged> result=new ArrayList<>();
        for (var group:groups) {
            // Stable sort retains configured priority among equally trusted sources.
            var ordered=group.stream().sorted(Comparator.<@NonNull Input>comparingInt(i -> i.approved() ? 0 : 1)
                .thenComparingInt(i -> i.official() ? 0 : 1)).toList();
            var primary=Objects.requireNonNull(ordered.getFirst());var event=primary.event();
            var starts=ordered.stream().flatMap(i -> i.event().starts().stream()).distinct().toList();
            var dates=starts.stream().map(EventNormalizer::date).filter(Objects::nonNull).distinct().toList();
            var times=starts.stream().map(EventNormalizer::time).filter(Objects::nonNull).distinct().toList();
            boolean conflict=dates.size()>1 || times.size()>1
                || ordered.stream().map(i -> EventLifecycle.signal(i.event())).distinct().count()>1
                || ordered.stream().anyMatch(i -> EventVerification.assess(i.event(),"",true).conflicting());
            if (dates.size()==1 && times.size()<=1) starts=List.of(dates.getFirst()+(times.isEmpty() ? "" : "T"+times.getFirst()));
            StringBuilder states=new StringBuilder();StringBuilder evidence=new StringBuilder();
            for (var origin:ordered) {
                String state=origin.event().state();
                if (!origin.official() && EventLifecycle.signal(origin.event()).equals("CANCELLED")) state="CANCELLATION_HINT UNCONFIRMED";
                states.append(state).append(' ');
                // Reserve room for every source instead of letting a long primary text
                // consume the entire merged evidence budget. Full originals stay in observations.
                String details=origin.event().evidence();
                var declared=GenreCoverage.declaredGenres(details);
                if(!declared.isEmpty()) evidence.append("Genres: ").append(String.join(", ",declared)).append('\n');
                int budget=Math.max(1,7000/ordered.size());
                evidence.append("Quelle: ").append(origin.event().url()).append('\n').append(details,0,Math.min(budget,details.length())).append('\n');
            }
            if (conflict) states.append(" SOURCE_CONFLICT");
            var reportedLocations=ordered.stream().map(i -> i.event().location()).filter(l -> !l.isBlank()).distinct().toList();
            if (reportedLocations.stream().anyMatch(a -> reportedLocations.stream().anyMatch(b ->
                    !locationMatches(a,b) && !locationMatches(b,a)))) states.append(" SOURCE_LOCATION_CONFLICT");
            String location=event.location().isBlank() ? ordered.stream().map(i -> i.event().location()).filter(l -> !l.isBlank()).findFirst().orElse("") : event.location();
            String text=ordered.size()==1 ? event.evidence() : evidence.substring(0,Math.min(8000,evidence.length()));
            var identities=ordered.stream().map(Input::event).filter(item -> !item.identity().isBlank()).toList();
            // The chosen source and the occurrence identity are independent. If a
            // detail page omitted its ID, keep the unique corroborated listing ID.
            var scoped=event;
            if(event.identity().isBlank() && !identities.isEmpty()) {
                var identified=Objects.requireNonNull(identities.getFirst());
                if (venue.isBlank() || identities.stream().map(EventExtractor.Event::identity).distinct().count()==1
                        && sameExactOccurrence(event,identified)) scoped=identified;
            }
            result.add(new Merged(primary,new EventExtractor.Event(scoped.identity(),event.title(),scoped.url(),starts,text,Objects.requireNonNull(states.toString()),location,ordered.stream().map(i -> i.event().place()).reduce(EventPlace.empty(),(left,right)->Objects.requireNonNull(left).merge(right)),ordered.stream().flatMap(i -> i.event().sourceCategories().stream()).distinct().toList()),List.copyOf(ordered)));
        }
        return result;
    }
    private static boolean separateEditions(Input left,Input right,Set<String> repeating) {
        var first=EventChangeMonitor.date(left.event());var second=EventChangeMonitor.date(right.event());
        if(first==null || second==null || first.equals(second)) return false;
        // Repeated observations of one external occurrence must be checked together,
        // including disagreements between pages of the same source.
        if(!left.event().identity().isBlank() && left.event().identity().equals(right.event().identity())) return false;
        if(left.sourceId().equals(right.sourceId())) return true;
        return repeating.contains(seriesKey(left)) || repeating.contains(seriesKey(right));
    }
    private static String seriesKey(Input input) { return input.sourceId()+"|"+EventNormalizer.text(input.event().title()); }
    private static boolean related(Input left,Input right,String venue,Set<String> repeating) {
        var a=left.event();var b=right.event();
        if (!EventMatcher.nameMatches(a.title(),b.title()) && !EventMatcher.nameMatches(b.title(),a.title())) return false;
        if(separateEditions(left,right,repeating)) return false;
        boolean sameIdentity=!a.identity().isBlank() && a.identity().equals(b.identity());
        if (sameIdentity) return true;
        if (EventNormalizer.distinctTimedOccurrences(a,b)) return false;
        // A disagreement about verification is not another occurrence. In a shared
        // programme, match only exact timed observations from the same website.
        if (!venue.isBlank() && (left.official() || !a.location().isBlank())
                && (right.official() || !b.location().isBlank()) && sameExactOccurrence(a,b)) return true;
        // An extraction has no configured venue yet. Same-page structured data
        // and the rendered card may describe the same occurrence.
        if (venue.isBlank()) {
            if (!left.sourceId().equals(right.sourceId())) return false;
            if (!a.url().equals(b.url()) && !a.url().equals(left.sourceId()) && !b.url().equals(right.sourceId())) return false;
            if (!a.location().isBlank() && !b.location().isBlank()
                    && !locationMatches(a.location(),b.location()) && !locationMatches(b.location(),a.location())) return false;
        } else if (!locationMatches(a.location(),venue) || !locationMatches(b.location(),venue)) return false;
        // An external unscoped listing cannot lend genres to a different venue.
        if ((!left.official() && a.location().isBlank()) || (!right.official() && b.location().isBlank())) return false;
        var da=EventChangeMonitor.date(a);var db=EventChangeMonitor.date(b);
        if (da==null || db==null) return false;
        if (da.equals(db)) return true;
        return a.identity().isBlank() || b.identity().isBlank();
    }
    static boolean sameExactOccurrence(EventExtractor.Event a,EventExtractor.Event b) {
        String title=EventNormalizer.text(a.title());
        if (title.isBlank() || !title.equals(EventNormalizer.text(b.title()))) return false;
        var day=EventChangeMonitor.date(a);
        if (day==null || !day.equals(EventChangeMonitor.date(b))) return false;
        var times=a.starts().stream().map(EventNormalizer::time).filter(Objects::nonNull).distinct().toList();
        var otherTimes=b.starts().stream().map(EventNormalizer::time).filter(Objects::nonNull).distinct().toList();
        if (times.size()!=1 || !times.equals(otherTimes)) return false;
        try {
            var first=SafeUrls.parse(CanonicalSourceUrl.of(a.url()));
            var second=SafeUrls.parse(CanonicalSourceUrl.of(b.url()));
            if (!SafeUrls.sameWebsite(first,second)) return false;
            // A stable detail reference corroborates even inconsistent place labels.
            if (SafeUrls.sameWebsitePage(first,second) &&
                    (detailReference(a,first) || detailReference(b,second))) return true;
        } catch (IllegalArgumentException ex) { return false; }
        // A shared website is not itself an occurrence ID. Require corroboration
        // by a detail reference, a matching reported place or a complete address.
        String first=EventNormalizer.text(a.location()).replace(" ","");
        String second=EventNormalizer.text(b.location()).replace(" ","");
        if (first.isBlank() || second.isBlank()) return a.place().sameConfirmedAddress(b.place());
        return first.equals(second) && !a.place().merge(b.place()).conflicting();
    }
    private static boolean detailReference(EventExtractor.Event event,java.net.URI url) {
        try {
            return !event.identity().isBlank() &&
                SafeUrls.sameWebsitePage(SafeUrls.parse(CanonicalSourceUrl.of(event.identity())),url);
        } catch (IllegalArgumentException ex) { return false; }
    }
    static boolean locationMatches(String location,String venue) {
        if (location.isBlank() || venue.isBlank()) return true;
        String reported=EventNormalizer.text(location), expected=EventNormalizer.text(venue);
        return (" "+reported+" ").contains(" "+expected+" ")
            || reported.replace(" ","").equals(expected.replace(" ",""));
    }
}
