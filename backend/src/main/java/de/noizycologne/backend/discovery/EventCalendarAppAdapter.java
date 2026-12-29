package de.noizycologne.backend.discovery;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.jsoup.Jsoup;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Reads the public, GET-only widget response; never executes its scripts or follows its links. */
public final class EventCalendarAppAdapter {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final int LIMIT = 200;
    // Explicit start statements only, not entry prices, ages, durations or doors.
    private static final Pattern START = Pattern.compile(
        "(?iu)^(?:ab|beginn\\s*:?|beginnt|start\\s*:?|starts(?: at)?)\\s+(\\d{1,2})(?::(\\d{2})(?:\\s+uhr)?|\\s+uhr)\\s*[.!]?$");

    private EventCalendarAppAdapter() { }

    public record Parsed(EventExtractor.Extraction extraction, List<@NonNull String> diagnostics) { }

    public static boolean supports(URI source) {
        return "https".equalsIgnoreCase(source.getScheme())
            && "api.eventcalendarapp.com".equalsIgnoreCase(source.getHost())
            && "/events".equals(source.getPath());
    }

    public static Parsed parse(String body, URI source) {
        return parse(body,source,null);
    }

    public static Parsed parse(String body,URI source,@Nullable LocalDate scanDay) {
        JsonNode root;
        try { root=JSON.readTree(body); }
        catch (RuntimeException invalid) { return failed("INVALID_JSON"); }
        if (root==null || !root.isObject() || !root.path("events").isArray()) return failed("INVALID_WIDGET_RESPONSE");
        var entries=root.path("events");
        var pages=root.path("pages");
        var errors=root.path("errors");
        List<@NonNull String> diagnostics=new ArrayList<>();
        // Without positive pagination/error evidence, absence cannot establish an empty calendar.
        if (!pages.path("current").isIntegralNumber() || !pages.path("total").isIntegralNumber()
                || !pages.path("current").toString().equals("1") || !pages.path("total").toString().equals("1"))
            diagnostics.add("WIDGET_PAGINATION_INCOMPLETE");
        if (!errors.isArray() || errors.size()!=0) diagnostics.add("WIDGET_ERRORS");
        if (entries.size()>LIMIT) diagnostics.add("EVENT_LIMIT");
        List<EventExtractor.@NonNull Event> events=new ArrayList<>();
        List<EventExtractor.@NonNull Event> past=new ArrayList<>();
        int skipped=0;
        for (var entry:entries) {
            if (events.size()>=LIMIT) break;
            var event=event(entry,source);
            if (event==null) skipped++;
            else if (scanDay!=null && DiscoveryDatePolicy.past(event,scanDay)) {
                if (past.size()<LIMIT) past.add(event);
            } else events.add(event);
        }
        // Keep bounded old observations only for change detection. They must never
        // crowd upcoming events out of the widget extraction budget.
        events.addAll(past.stream().limit(LIMIT-events.size()).toList());
        if (skipped>0) diagnostics.add("INVALID_WIDGET_ENTRIES: "+skipped);
        boolean complete=diagnostics.isEmpty();
        String status=events.isEmpty() ? (complete ? "NO_EVENTS" : "UNINTERPRETABLE")
            : !complete ? "PARTIAL_FAILURE" : events.stream().allMatch(PartyOnlyPolicy::concert) ? "EXCLUDED_CONCERTS" : "EVENTS_FOUND";
        return new Parsed(new EventExtractor.Extraction(List.copyOf(events),status,complete),List.copyOf(diagnostics));
    }

    private static Parsed failed(@NonNull String diagnostic) {
        return new Parsed(new EventExtractor.Extraction(List.of(),"UNINTERPRETABLE",false),List.of(diagnostic));
    }

    private static EventExtractor.@Nullable Event event(JsonNode entry, URI source) {
        String title=text(entry,"summary").strip();
        String calendar=identifier(entry,"calendar_id"), uuid=identifier(entry,"uuid"), occurrence=identifier(entry,"ecaRepeatId");
        String rawTime=text(entry,"timezoneStart"), timezone=text(entry,"timezone");
        if (title.isBlank() || calendar.isBlank() || uuid.isBlank() || rawTime.isBlank() || timezone.isBlank()
                || !entry.path("utcStartTime").isIntegralNumber() || !entry.path("isAllDayEvent").isBoolean()) return null;
        if (entry.path("deleted").asBoolean(false)) return null; // Deletion is not a confirmed cancellation.
        String identity="eca:"+calendar+":"+uuid+(occurrence.isBlank() ? "" : ":"+occurrence);
        List<@NonNull String> starts=new ArrayList<>();
        String state="";
        LocalDateTime local;
        ZoneId zone;
        try {
            zone=ZoneId.of(timezone);
            var utc=Instant.ofEpochSecond(Long.parseLong(entry.path("utcStartTime").toString()));
            local=LocalDateTime.parse(rawTime);
            var zoned=utc.atZone(zone);
            boolean allDay=entry.path("isAllDayEvent").asBoolean(false);
            starts.add(Objects.requireNonNull(allDay ? local.toLocalDate().toString() : utc.toString()));
            if (!local.equals(zoned.toLocalDateTime())) {
                state+=" SOURCE_CONFLICT: UTC und lokale Kalenderzeit widersprechen sich";
                if (!allDay) addAlternative(starts,local,zone);
            }
            if (!BERLIN.equals(zone)) state+=" SPECULATIVE_TIMEZONE";
        } catch (DateTimeException | NumberFormatException invalid) { return null; }

        var descriptionDoc=Jsoup.parseBodyFragment(text(entry,"description"));
        String description=descriptionDoc.text();
        String shortDescription=Jsoup.parseBodyFragment(text(entry,"eventShortDescription")).text();
        String content=title+"\n"+shortDescription+"\n"+description;
        state+=" "+EventLifecycle.stateFromText(content);
        if (!entry.path("isAllDayEvent").asBoolean(false)) {
            // Require a standalone start statement, not an advertised sub-event
            // such as "Drag Show ab 20:30 Uhr" inside a broader programme.
            for (var block:descriptionDoc.select("body,p,div,li")) {
                var match=START.matcher(block.text().strip());
                if (!match.matches()) continue;
                try {
                    var stated=LocalTime.of(Integer.parseInt(match.group(1)),match.group(2)==null ? 0 : Integer.parseInt(match.group(2)));
                    if (!local.toLocalTime().equals(stated)) {
                        state+=" SOURCE_CONFLICT: Beginn laut Beschreibung "+stated;
                        addAlternative(starts,local.toLocalDate().atTime(stated),zone);
                    }
                } catch (DateTimeException | NumberFormatException ignored) {
                    state+=" SOURCE_CONFLICT: ungültige Startzeit in Beschreibung";
                    break;
                }
            }
        }
        // Keep only scoped public image references as evidence. Never download or auto-publish them.
        String thumbnail=publicImage(text(entry,"thumbnail")), image=publicImage(text(entry,"image"));
        String evidence=clip(content,7000)+(thumbnail.isBlank() ? "" : "\nFlyer (Vorschau): "+thumbnail)
                +(image.isBlank() ? "" : "\nFlyer (Bild): "+image);
        return new EventExtractor.Event(identity,clip(title,500),source.toString(),List.copyOf(starts),clip(evidence,8000),
            state.strip(),text(entry,"venueName"),EventPlace.empty());
    }

    /** Preserve each explicit alternative instead of writing one disputed start as if confirmed.
     * Do not silently shift a nonexistent local time across a DST gap. */
    private static void addAlternative(List<@NonNull String> starts,LocalDateTime local,ZoneId zone) {
        for (var offset:zone.getRules().getValidOffsets(local)) {
            String alternative=Objects.requireNonNull(local.atOffset(offset).toInstant().toString());
            if (!starts.contains(alternative)) starts.add(alternative);
        }
    }

    private static String identifier(JsonNode node,String key) {
        String value=text(node,key);
        if (node.path(key).isIntegralNumber()) value=node.path(key).toString();
        return value.matches("[a-zA-Z0-9_-]{1,100}") ? value : "";
    }

    private static @NonNull String text(JsonNode node,String key) {
        var value=node.path(key);
        if (!value.isString()) return "";
        String result=value.asString("");
        return result==null ? "" : result;
    }

    private static String publicImage(String value) {
        if (value.isBlank() || value.length()>500) return "";
        try { return SafeUrls.parse(value).toString(); }
        catch (IllegalArgumentException unsafe) { return ""; }
    }

    private static String clip(String value,int length) {
        return value.length()<=length ? value : value.substring(0,length);
    }
}
