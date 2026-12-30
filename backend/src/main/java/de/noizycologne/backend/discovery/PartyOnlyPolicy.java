package de.noizycologne.backend.discovery;

import java.net.URI;

/** Concert events are excluded; a separately titled aftershow party is evaluated on its own. */
final class PartyOnlyPolicy {
    static EventTypeClassifier.Result classify(EventExtractor.Event event,boolean knownParty) {
        return EventTypeClassifier.classify(event.title(),event.evidence(),event.sourceCategories(),knownParty);
    }
    static boolean concert(String title,String evidence) {
        return EventTypeClassifier.classify(title,evidence,java.util.List.of(),false).type()==EventTypeClassifier.Type.CONCERT;
    }
    static boolean concert(EventExtractor.Event event) { return classify(event,false).type()==EventTypeClassifier.Type.CONCERT; }
    static boolean excluded(EventExtractor.Event event) {
        var type=classify(event,false).type();
        return type==EventTypeClassifier.Type.CONCERT || type==EventTypeClassifier.Type.OTHER;
    }
    static boolean blocked(EventExtractor.Event event) {
        var result=classify(event,false);
        return result.type()==EventTypeClassifier.Type.CONCERT || result.type()==EventTypeClassifier.Type.OTHER || disputed(result);
    }
    static boolean disputed(EventTypeClassifier.Result result) {
        return result.type()==EventTypeClassifier.Type.HYBRID || result.type()==EventTypeClassifier.Type.CONFLICTING;
    }
    static boolean separateAftershow(org.jsoup.nodes.Document doc) {
        return doc.select("h2,h3,[itemprop=name]").stream().anyMatch(heading ->
            EventNormalizer.text(heading.text()).matches(".*\\b(aftershow ?party|after ?party)\\b.*") && !concert(heading.text(),""));
    }
    static boolean concertPage(org.jsoup.nodes.Document doc) {
        String title=EventNormalizer.text(doc.title());
        var h1=doc.selectFirst("main h1, h1");
        String heading=h1==null ? "" : EventNormalizer.text(h1.text());
        boolean mixed=(title+" "+heading).matches(".*\\b(party|partys|parties|clubnacht)\\b.*");
        return !mixed && (title.matches("^(konzerte|concerts|concert|live shows)\\b.*")
                || heading.matches("^(konzerte|concerts|concert|live shows)\\b.*"));
    }

    static boolean concertLink(String label, URI url) {
        return EventNormalizer.text(label).matches("live|live shows|konzerte|konzert|concert|concerts")
                || url.getPath().matches("(?i).*/(konzerte|concerts|live-shows)/?");
    }
    private PartyOnlyPolicy() { }
}
