package de.noizycologne.backend.discovery;

import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.NonNull;

/** Pure event-type classification. It does not know venues, HTML, genres, or times. */
public final class EventTypeClassifier {
    public enum Type { PARTY, CONCERT, OTHER, HYBRID, UNKNOWN, CONFLICTING }
    public enum Basis { CATEGORY, TITLE, DESCRIPTION, KNOWN_SERIES, NONE, CONFLICT }
    public record Result(Type type, Basis basis, String reason) { }

    private static final Pattern CONCERT = Pattern.compile("\\b([\\p{L}]*konzert(e)?|concerts?|tournee|tribute show)\\b");
    private static final Pattern PARTY = Pattern.compile("\\b([\\p{L}]*partys?|[\\p{L}]*parties|clubnacht|club night|clubbing|dj night|dance night|dj set|disco)\\b");
    private static final Pattern AFTERSHOW = Pattern.compile("\\b(aftershow ?party|after ?party)\\b");
    private static final Pattern OTHER = Pattern.compile("\\b(poetry slam|comedy|stand up|lesung|reisevortrag|geschlossene gesellschaft|pitchen statt swipen|flohmarkt|flea market|workshop)\\b");
    // A reference to a different concert or an explicit negation is not evidence that
    // this occurrence is a concert. Do not remove arbitrary sentences containing concert.
    private static final Pattern REFERENCE = Pattern.compile("\\b(nach dem konzert|im anschluss an das konzert|after (the )?(concert|show)|kein(e|em|en)? konzert|not a concert|no concert)\\b");
    private static final Pattern CONCERT_FIRST = Pattern.compile("\\b([\\p{L}]*konzert(e)?|concert) (?:(?:mit |with )(?:djs?|aftershow ?party)|(?:mit |und )?(?:anschließender |anschliessender |anschließend |anschliessend |followed by )(?:party|aftershow ?party)|und aftershow ?party)\\b");
    private static final Pattern CONCERT_ASSERTION = Pattern.compile("\\b(dies ist|es ist|this is) (ein |a )?([\\p{L}]*konzert|concert)\\b");
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\"<>]+");

    private EventTypeClassifier() { }

    /** Exact category labels only; MusicEvent and generic live/show labels are ambiguous. */
    public static @NonNull Type category(String label) {
        return switch (EventNormalizer.text(label)) {
            case "party", "partys", "parties", "clubnacht", "club night", "clubnight",
                 "clubbing", "dj night", "dance party", "disco", "aftershowparty",
                 "aftershow party", "after party", "afterparty" -> Type.PARTY;
            case "konzert", "konzerte", "concert", "concerts", "concertevent",
                 "concert event", "live konzert", "live concert" -> Type.CONCERT;
            case "culture event", "kulturveranstaltung", "kultur event", "poetry slam",
                 "comedy", "comedyevent", "theaterevent", "literaryevent", "workshop",
                 "flohmarkt", "flea market" -> Type.OTHER;
            default -> Type.UNKNOWN;
        };
    }

    private static String text(String value) {
        return EventNormalizer.text(URL.matcher(value == null ? "" : value).replaceAll(" "));
    }
    private static boolean contains(Pattern pattern, String value) { return pattern.matcher(value).find(); }
    private static Result result(Type type, Basis basis, String reason) { return new Result(type,basis,reason); }

    /**
     * Categories are separately extracted scoped labels, not arbitrary keywords.
     * An explicit concert-first programme remains excluded; an independent aftershow
     * is a party. Contradictions never become automatically eligible.
     */
    public static Result classify(String title, String description, List<@NonNull String> categories, boolean knownParty) {
        String name=text(title), context=text(description);
        String primaryName=REFERENCE.matcher(name).replaceAll("");
        String primaryContext=REFERENCE.matcher(context).replaceAll("");
        boolean nameConcert=contains(CONCERT,primaryName);
        boolean nameParty=contains(PARTY,primaryName);
        boolean aftershow=contains(AFTERSHOW,primaryName) && !nameConcert;
        boolean contextConcert=contains(CONCERT,primaryContext);
        boolean concertFirst=contains(CONCERT_FIRST,primaryContext) || contains(CONCERT_FIRST,primaryName);
        boolean other=contains(OTHER,primaryName);
        var explicit=EnumSet.noneOf(Type.class);
        for (String value:categories) {
            @NonNull Type type=category(value);
            if(type!=Type.UNKNOWN) explicit.add(type);
        }
        if(explicit.size()>1) return result(Type.CONFLICTING,Basis.CONFLICT,"Widersprüchliche Veranstaltungskategorien");
        if(explicit.contains(Type.CONCERT)) {
            if(aftershow) return result(Type.CONFLICTING,Basis.CONFLICT,"Konzertkategorie widerspricht eigenständiger Aftershowparty");
            return result(Type.CONCERT,Basis.CATEGORY,"Explizite Konzertkategorie");
        }
        if(explicit.contains(Type.OTHER)) {
            if(nameParty || nameConcert) return result(Type.CONFLICTING,Basis.CONFLICT,"Andere Veranstaltungskategorie widerspricht dem Titel");
            return result(Type.OTHER,Basis.CATEGORY,"Explizite Nicht-Party-Kategorie");
        }
        if(explicit.contains(Type.PARTY)) {
            if(nameConcert || concertFirst || other || contains(CONCERT_ASSERTION,primaryContext)) return result(Type.CONFLICTING,Basis.CONFLICT,"Partykategorie widerspricht Veranstaltungsbeschreibung oder Titel");
            return result(Type.PARTY,Basis.CATEGORY,"Explizite Partykategorie");
        }
        if(nameConcert) {
            if(nameParty && !concertFirst) return result(Type.HYBRID,Basis.TITLE,"Konzert und Party im selben Titel");
            return result(Type.CONCERT,Basis.TITLE,"Konzert im Veranstaltungstitel");
        }
        if(concertFirst) return result(Type.CONCERT,Basis.DESCRIPTION,"Konzert mit integriertem Folgeprogramm");
        if(aftershow) {
            if(contextConcert) return result(Type.CONFLICTING,Basis.CONFLICT,"Aftershowparty mit nicht eindeutig zuordenbarem Konzertbeleg");
            return result(Type.PARTY,Basis.TITLE,"Eigenständig betitelte Aftershowparty");
        }
        if(contextConcert) {
            if(nameParty) return result(Type.CONFLICTING,Basis.CONFLICT,"Partytitel mit nicht eindeutig zuordenbarem Konzertbeleg");
            return result(Type.CONCERT,Basis.DESCRIPTION,"Konzertbeleg in der Veranstaltung");
        }
        if(other && nameParty) return result(Type.CONFLICTING,Basis.CONFLICT,"Party und anderes Veranstaltungsformat im Titel");
        if(other) return result(Type.OTHER,Basis.TITLE,"Expliziter Nicht-Party-Titel");
        if(nameParty) return result(Type.PARTY,Basis.TITLE,"Partyformat im Veranstaltungstitel");
        if(knownParty) return result(Type.PARTY,Basis.KNOWN_SERIES,"Eindeutig erkannte Partyreihe");
        if(contains(PARTY,primaryContext)) return result(Type.PARTY,Basis.DESCRIPTION,"Partyformat in der Veranstaltungsbeschreibung");
        return result(Type.UNKNOWN,Basis.NONE,"Veranstaltungstyp nicht eindeutig belegt");
    }
}
