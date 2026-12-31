package de.noizycologne.backend.discovery;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

/** Quality of the extracted occurrence, independent of series identity and lifecycle. */
public final class EventVerification {
    private EventVerification() { }
    public record Result(String status,List<@NonNull String> reasons,@Nullable LocalDate date,List<@NonNull String> startTimes) {
        public boolean sufficient() { return status.equals("VERIFIED"); }
        public boolean conflicting() { return status.equals("CONFLICTING_DATA"); }
    }
    public static Result assess(EventExtractor.Event event,String venueName) {
        return assess(event,venueName,false);
    }
    static Result assess(EventExtractor.Event event,String venueName,boolean officialProgramme) {
        List<@NonNull String> missing=new ArrayList<>();
        List<@NonNull String> conflicts=new ArrayList<>();
        List<@NonNull String> speculative=new ArrayList<>();
        String state=EventNormalizer.text(event.state());
        if (EventNormalizer.text(event.title()).isBlank()) missing.add("Auswertbarer Veranstaltungstitel fehlt");
        if (state.contains("rohdaten unvollständig") || state.contains("legacy incomplete"))
            missing.add("Rohdaten der Quelle sind unvollständig; erneuter Abruf erforderlich");
        Set<LocalDate> days=new HashSet<>(); Set<LocalTime> times=new HashSet<>();
        for (String raw:event.starts()) {
            var date=EventNormalizer.date(raw);
            if (date==null) missing.add("Startdatum fehlt oder ist unvollständig"); else days.add(date);
            var time=EventNormalizer.time(raw);
            if (time!=null) times.add(time);
        }
        if (days.isEmpty()) missing.add("Vollständiges Startdatum fehlt");
        if (days.size()>1) conflicts.add("Widersprüchliche Starttage in den Quellenangaben");
        if (times.size()>1) conflicts.add("Widersprüchliche Startzeiten in den Quellenangaben");
        String venue=EventNormalizer.text(venueName), location=EventNormalizer.text(event.location());
        if (!officialProgramme && !DiscoveryBatchMerger.locationMatches(location,venue))
            conflicts.add("Veranstaltungsort laut Quelle: „"+event.location()+"“; zugeordnete Location: „"+venueName+"“");
        if (!officialProgramme && state.contains("source location conflict"))
            conflicts.add("Quellenbefunde nennen unterschiedliche Veranstaltungsorte");
        if (state.matches(".*\\b(source conflict|data conflict|location widerspruch|abweichende location)\\b.*"))
            conflicts.add("Widersprüchliche Angaben innerhalb der Quellenbefunde");
        if (state.matches(".*\\b(tentative|speculative|speculative timezone|termin unbestätigt|unbestätigter termin|unbekannte zeitzone)\\b.*")
                || state.matches(".*\\bfreitag (oder|und) samstag\\b.*"))
            speculative.add("Terminangaben sind vorläufig oder nicht zuverlässig interpretierbar");
        LocalDate day=days.size()==1 ? days.iterator().next() : null;
        List<@NonNull String> startTimes=new ArrayList<>();
        for (var time:times.stream().sorted().toList()) startTimes.add(Objects.requireNonNull(time.toString()));
        if (!conflicts.isEmpty()) return new Result("CONFLICTING_DATA",List.copyOf(conflicts),day,List.copyOf(startTimes));
        if (!missing.isEmpty()) return new Result("MISSING_DATA",missing.stream().distinct().toList(),day,List.copyOf(startTimes));
        if (!speculative.isEmpty()) return new Result("SPECULATIVE",List.copyOf(speculative),day,List.copyOf(startTimes));
        return new Result("VERIFIED",List.of(startTimes.isEmpty()
            ? "Veranstaltungstitel und eindeutiger Starttag sind auswertbar; Uhrzeit nicht belegt"
            : "Veranstaltungstitel, Starttag und Startzeit sind auswertbar"),day,List.copyOf(startTimes));
    }
}
