package de.noizycologne.backend.discovery;

import org.jspecify.annotations.NonNull;
import de.noizycologne.backend.venue.Venue;
import de.noizycologne.backend.venue.VenueRepository;
import de.noizycologne.backend.party.PartySeries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

/** Serializes reconciliation with editorial decisions and calendar imports. */
@Service
@Transactional
public class EventCandidateProcessor {
    private final DiscoveryKeywordService keywords;
    private final DiscoveryStore store;
    private final EventChangeMonitor monitor;
    private final DiscoveryEvaluationService evaluator;
    private final EventImportService importer;
    private final DiscoveryGeographyService geography;
    private final VenueRepository venues;
    public EventCandidateProcessor(DiscoveryKeywordService keywords,DiscoveryStore store,DiscoveryEvaluationService evaluator,EventImportService importer,EventChangeMonitor monitor,DiscoveryGeographyService geography,VenueRepository venues) {
        this.keywords=keywords;this.store=store;this.evaluator=evaluator;this.importer=importer;this.monitor=monitor;this.geography=geography;this.venues=venues;
    }
    public void process(Venue venue,String sourceId,EventExtractor.Event event,List<@NonNull PartySeries> known,
            Map<String,List<String>> aliases,List<String> genres,boolean approved) {
        process(venue,sourceId,event,known,aliases,genres,approved,null);
    }
    /** Unassigned portal events remain reviewable without inventing a venue. */
    public void processSpecial(String sourceId,EventExtractor.Event sourceEvent,String operation) {
        store.jdbc().execute("SELECT pg_advisory_xact_lock(73624602)");
        if (!Boolean.TRUE.equals(store.jdbc().queryForObject("SELECT EXISTS(SELECT 1 FROM discovery_sources WHERE id=? AND venue_id IS NULL AND enabled AND deleted_at IS NULL)",Boolean.class,sourceId))) return;
        var finding=geography.record(sourceId,sourceEvent);
        if (finding.result().status().equals("UNRESOLVED") && keywords.match(finding.event())==null && !PartyOnlyPolicy.concert(finding.event())) return;
        var event=finding.event();
        String identity=EventChangeMonitor.identity(event),fingerprint=EventChangeMonitor.fingerprint(event);
        var previous=store.jdbc().queryForList("SELECT * FROM discovery_candidates WHERE (source_id=? AND identity_key=?) OR id=?",sourceId,identity,finding.candidateId());
        var day=EventChangeMonitor.date(event);
        if(previous.isEmpty() && day!=null) {
            var matches=store.jdbc().queryForList("SELECT * FROM discovery_candidates WHERE venue_id IS NULL AND event_date=?",day)
                .stream().filter(row -> sameUnassignedOccurrence(evaluator.event(row),event)).toList();
            if(matches.size()==1) previous=matches;
        }
        if(day!=null && !previous.isEmpty()) {
            var matching=previous.stream().filter(row -> row.get("event_date") instanceof java.sql.Date date && date.toLocalDate().equals(day)).toList();
            if(!matching.isEmpty()) previous=matching;
            var prior=Objects.requireNonNull(previous.getFirst());
            var priorDay="AUTOMATIC".equals(prior.get("decision_origin")) && prior.get("event_date") instanceof java.sql.Date storedDay
                ? storedDay.toLocalDate() : EventChangeMonitor.date(evaluator.event(prior));
            if(priorDay!=null && !priorDay.equals(day)
                && prior.get("calendar_entry_id")==null && ("AUTOMATIC".equals(prior.get("decision_origin")) || List.of("REJECTED","IGNORED").contains(prior.get("status"))) && EventLifecycle.signal(event).equals("ACTIVE")) {
                identity=EventNormalizer.hash("edition|"+EventChangeMonitor.identity(event)+"|"+day);
                previous=store.jdbc().queryForList("SELECT * FROM discovery_candidates WHERE source_id=? AND identity_key=?",sourceId,identity);
            }
        }
        var old=previous.isEmpty() ? null : previous.getFirst();
        String venueId=old==null || old.get("venue_id")==null ? finding.result().venueId() : (String)old.get("venue_id");
        String venueName=old!=null && venueId!=null ? (String)store.candidate((String)old.get("id")).get("venue_name") : "";
        if(old!=null) {
            store.jdbc().update("UPDATE discovery_candidates SET last_seen_at=now() WHERE id=?",old.get("id"));
            if(operation!=null) monitor.rememberOrigin((String)old.get("id"),sourceId,event,operation);
            store.jdbc().update("UPDATE discovery_geo_events SET candidate_id=? WHERE id=?",old.get("id"),finding.id());
        }
        var result=old!=null && keywords.released(old) ? evaluator.evaluate(old,evaluator.rules()) : evaluator.evaluate(event,venueId,venueName,false,evaluator.rules());
        // Keyword exclusion takes precedence over an unresolved legacy manual
        // review. It never changes imported/rejected entries or explicit releases.
        var filterHit=keywords.match(event);
        if(old!=null && venueId==null && old.get("calendar_entry_id")==null
            && "MANUAL".equals(old.get("decision_origin"))
            && List.of("NEEDS_REVIEW","NEEDS_INQUIRY","READY").contains(old.get("status"))
            && filterHit!=null && !keywords.released(old)) {
            String why=filterHit.explanation();
            store.jdbc().update("""
                UPDATE discovery_candidates SET status='IGNORED',decision_origin='AUTOMATIC',reason=?,
                automatic_reason=?,raw_event=?,fingerprint=?,evidence=?,source_url=?,
                matcher_version=?,evaluated_at=now(),updated_at=now() WHERE id=?
                """,why,why,evaluator.raw(event),fingerprint,event.evidence(),
                SafeUrls.parse(event.url()).toString(),EventMatcher.VERSION,old.get("id"));
            keywords.remember((String)old.get("id"),event);
            store.audit((String)old.get("id"),(String)old.get("status"),operation);
            return;
        }
        if (old!=null && (!"AUTOMATIC".equals(old.get("decision_origin")) || "REJECTED".equals(old.get("status")))) {
            if (!fingerprint.equals(old.get("fingerprint")) || !EventMatcher.VERSION.equals(old.get("matcher_version"))) {
                store.jdbc().update("UPDATE discovery_candidates SET raw_event=?,fingerprint=?,evidence=?,source_url=?,automatic_reason=?,matching_class=?,matcher_version=?,evaluated_at=now(),last_evaluation_id=?,updated_at=now() WHERE id=?",
                    evaluator.raw(event),fingerprint,event.evidence(),SafeUrls.parse(event.url()).toString(),result.reason(),result.classification(),EventMatcher.VERSION,operation,old.get("id"));
                store.technicalAudit((String)old.get("id"),(String)old.get("matching_class"),operation);
            }
            return;
        }
        // A confirmed venue identity allows the regular reconciliation/import rules,
        // including source approval, duplicate checks and calendar/cancellation guards.
        if (venueId!=null && venueId.equals(finding.result().venueId())) {
            if (old!=null && old.get("venue_id")==null) {
                int assigned=store.jdbc().update("UPDATE discovery_candidates SET venue_id=? WHERE id=? AND NOT EXISTS(SELECT 1 FROM discovery_candidates other WHERE other.venue_id=? AND other.identity_key=? AND other.id<>?)",venueId,old.get("id"),venueId,old.get("identity_key"),old.get("id"));
                if (assigned==0) return;
            }
            var venue=venues.findById(venueId).orElseThrow();
            var rules=evaluator.rules();
            boolean approved=Boolean.TRUE.equals(store.jdbc().queryForObject("SELECT approved FROM discovery_sources WHERE id=?",Boolean.class,sourceId));
            process(venue,sourceId,event,rules.parties(),rules.aliases(),new ArrayList<>(rules.genres()),approved,operation);
            var assigned=store.jdbc().queryForList("SELECT i.candidate_id FROM discovery_candidate_identities i JOIN discovery_candidates c ON c.id=i.candidate_id WHERE i.venue_id=? AND i.identity_key IN (?,?) ORDER BY (c.event_date IS NOT DISTINCT FROM ?::date) DESC,c.id LIMIT 1",venueId,identity,EventNormalizer.hash("edition|"+EventChangeMonitor.identity(event)+"|"+day),day);
            if(!assigned.isEmpty()) {
                Object assignedId=Objects.requireNonNull(assigned.getFirst()).get("candidate_id");
                store.jdbc().update("UPDATE discovery_geo_events SET candidate_id=? WHERE id=?",assignedId,finding.id());
                store.jdbc().update("UPDATE discovery_candidates SET geo_status='INSIDE',geo_reason=? WHERE id=?",finding.result().reason(),assignedId);
            }
            return;
        }
        if (old!=null && (old.get("venue_id")!=null || old.get("calendar_entry_id")!=null)) return;
        if (old!=null && fingerprint.equals(old.get("fingerprint")) && EventMatcher.VERSION.equals(old.get("matcher_version")) && result.reason().equals(old.get("reason"))) return;
        var days=event.starts().stream().map(EventNormalizer::date).distinct().toList();
        var times=event.starts().stream().map(EventNormalizer::time).distinct().toList();
        String id=old==null ? UUID.randomUUID().toString() : (String)old.get("id");
        String stableIdentity=old==null?identity:(String)old.get("identity_key");
        String owningSource=old==null?sourceId:(String)old.get("source_id");
        store.jdbc().update("""
            INSERT INTO discovery_candidates(id,venue_id,source_id,identity_key,fingerprint,title,source_url,event_date,start_time,evidence,status,reason,party_id,matching_class,automatic_reason,matcher_version,evaluated_at,last_evaluation_id,raw_event)
            VALUES (?,NULL,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now(),?,?)
            ON CONFLICT(source_id,identity_key) WHERE venue_id IS NULL DO UPDATE SET
             fingerprint=excluded.fingerprint,title=excluded.title,source_url=excluded.source_url,event_date=excluded.event_date,start_time=excluded.start_time,
             evidence=excluded.evidence,status=excluded.status,reason=excluded.reason,party_id=excluded.party_id,matching_class=excluded.matching_class,
             automatic_reason=excluded.automatic_reason,matcher_version=excluded.matcher_version,evaluated_at=now(),last_evaluation_id=excluded.last_evaluation_id,raw_event=excluded.raw_event,updated_at=now()
            """,id,owningSource,stableIdentity,fingerprint,event.title(),SafeUrls.parse(event.url()).toString(),days.size()==1 ? days.getFirst() : null,times.size()==1 ? times.getFirst() : null,event.evidence(),result.status(),result.reason(),result.partyId(),result.classification(),result.reason(),EventMatcher.VERSION,operation,evaluator.raw(event));
        store.jdbc().update("UPDATE discovery_geo_events SET candidate_id=? WHERE id=?",id,finding.id());
        store.jdbc().update("UPDATE discovery_candidates SET geo_status=?,geo_reason=? WHERE id=?",finding.result().status(),finding.result().reason(),id);
        if(venueId!=null) store.jdbc().update("UPDATE discovery_candidates SET venue_id=? WHERE id=? AND venue_id IS NULL AND NOT EXISTS(SELECT 1 FROM discovery_candidates other WHERE other.venue_id=? AND other.identity_key=? AND other.id<>?)",venueId,id,venueId,identity,id);
        keywords.remember(id,event);
        store.jdbc().update("UPDATE discovery_candidates SET last_seen_at=now() WHERE id=?",id);
        if(!keywords.unchangedDecision(old,event,result.status(),result.reason())) store.audit(id,old==null ? null : (String)old.get("status"),operation);
        if(operation!=null) monitor.rememberOrigin(id,sourceId,event,operation);
    }
    private static boolean sameUnassignedOccurrence(EventExtractor.Event before,EventExtractor.Event event) {
        if(EventNormalizer.distinctTimedOccurrences(before,event) || !EventNormalizer.text(before.title()).equals(EventNormalizer.text(event.title()))) return false;
        if(event.identity().startsWith("https://") && event.identity().equals(before.identity())) return true;
        // Same title, day and reported place across portals identify one occurrence.
        // Confirmed places must agree; different start times were rejected above.
        return !event.location().isBlank() && EventNormalizer.text(event.location()).equals(EventNormalizer.text(before.location()))
            && !event.place().conflicting() && !before.place().conflicting()
            && (CologneGeography.keys(event.place()).stream().anyMatch(CologneGeography.keys(before.place())::contains)
                || !event.place().city().isBlank() && CologneGeography.name(event.place().city()).equals(CologneGeography.name(before.place().city())));
    }
    private static boolean compatibleFallback(EventExtractor.Event before,EventExtractor.Event current,String venue) {
        if (!EventNormalizer.text(before.title()).equals(EventNormalizer.text(current.title()))
                || EventChangeMonitor.date(before)==null || !Objects.equals(EventChangeMonitor.date(before),EventChangeMonitor.date(current))
                || !EventLifecycle.signal(before).equals("ACTIVE") || !EventLifecycle.signal(current).equals("ACTIVE")
                || !EventVerification.assess(current,venue).sufficient()) return false;
        if (!before.location().isBlank() && !current.location().isBlank()
                && !EventNormalizer.text(before.location()).equals(EventNormalizer.text(current.location()))) return false;
        return java.util.stream.Stream.concat(before.starts().stream(),current.starts().stream())
            .map(EventNormalizer::time).filter(Objects::nonNull).distinct().count()<=1;
    }
    /**
     * A dated legacy listing without a source identity could survive beside an undated
     * card with a detail URL. Reclassify only an exactly corroborated, untouched
     * automatic observation when that occurrence receives explicit concert evidence.
     * The venue assignment may be wrong (e.g. a shared programme of several halls);
     * compare the reported venue instead. Never infer a concert from a similar title.
     * Same enabled source only: import approval does not govern exclusion of its own old data.
     */
    private void reconcileConcertListingShadows(Venue venue,String sourceId,EventExtractor.Event event,
            LocalDate date,String fingerprint,String operation) {
        if (date==null || event.identity().isBlank()) return;
        var type=PartyOnlyPolicy.classify(event,false);
        if (type.type()!=EventTypeClassifier.Type.CONCERT || event.sourceCategories().isEmpty()) return;
        var times=event.starts().stream().map(EventNormalizer::time).distinct().toList();
        if (times.size()!=1 || times.getFirst()==null) return;
        var time=times.getFirst();
        if (!Boolean.TRUE.equals(store.jdbc().queryForObject(
                "SELECT EXISTS(SELECT 1 FROM discovery_sources WHERE id=? AND venue_id=? AND enabled AND deleted_at IS NULL)",Boolean.class,sourceId,venue.getId()))) return;
        var shadows=store.jdbc().queryForList("""
            SELECT * FROM discovery_candidates WHERE venue_id=? AND source_id=? AND event_date=? AND start_time=?
             AND decision_origin='AUTOMATIC' AND status IN ('NEEDS_INQUIRY','NEEDS_REVIEW')
             AND calendar_entry_id IS NULL AND party_id IS NULL AND inquiry_status='NONE'
             AND raw_event IS NOT NULL
            """,venue.getId(),sourceId,date,time);
        for (var shadow:shadows) {
            var old=evaluator.event(shadow);
            var priorType=PartyOnlyPolicy.classify(old,false);
            boolean weakType=priorType.type()==EventTypeClassifier.Type.UNKNOWN
                || priorType.type()==EventTypeClassifier.Type.PARTY && priorType.basis()==EventTypeClassifier.Basis.DESCRIPTION;
            if (!old.identity().isBlank() || !EventNormalizer.text(old.title()).equals(EventNormalizer.text(event.title()))
                    || !sameReportedPlace(old,event)
                    || !Objects.equals(EventChangeMonitor.date(old),date)
                    || !old.starts().stream().map(EventNormalizer::time).distinct().toList().equals(times)
                    || !weakType) continue;
            String id=(String)shadow.get("id");
            String reason="Konzert statt Clubparty: "+type.reason();
            store.jdbc().update("""
                UPDATE discovery_candidates SET previous_status=status,status='IGNORED',matching_class='IGNORED',
                 reason=?,automatic_reason=?,raw_event=?,fingerprint=?,source_url=?,evidence=?,
                 matcher_version=?,evaluated_at=now(),last_seen_at=now(),last_evaluation_id=?,updated_at=now()
                WHERE id=?
                """,reason,reason,evaluator.raw(event),fingerprint,SafeUrls.parse(event.url()).toString(),event.evidence(),EventMatcher.VERSION,operation,id);
            keywords.remember(id,event);
            store.audit(id,(String)shadow.get("status"),operation,(String)shadow.get("matching_class"));
            if(operation!=null) monitor.rememberOrigin(id,sourceId,event,operation);
        }
    }
    /** Missing venue names are not evidence of different venues, but require a complete,
     * independently corroborated address. Never use a shared address to override two names. */
    private static boolean sameReportedPlace(EventExtractor.Event old,EventExtractor.Event current) {
        if(old.place().merge(current.place()).conflicting()) return false;
        String before=EventNormalizer.text(old.location()).replace(" ",""),now=EventNormalizer.text(current.location()).replace(" ","");
        if(!before.isBlank() || !now.isBlank()) return !before.isBlank() && before.equals(now);
        var a=old.place();var b=current.place();
        return !a.city().isBlank() && !a.street().isBlank() && !a.postalCode().isBlank()
            && CologneGeography.name(a.city()).equals(CologneGeography.name(b.city()))
            && CologneGeography.name(a.street()).equals(CologneGeography.name(b.street()))
            && a.postalCode().equals(b.postalCode());
    }
    static final String OCCURRENCE_DUPLICATE="Automatisch zusammengeführte Termindublette";
    static boolean archivedOccurrence(Map<String,Object> row) {
        return "DUPLICATE".equals(row.get("status")) && OCCURRENCE_DUPLICATE.equals(row.get("automatic_reason"));
    }
    private List<Map<String,Object>> byIdentity(String venue,String identity) {
        // Alias mappings are authoritative after an existing shadow is archived.
        return store.jdbc().queryForList("""
            SELECT c.* FROM discovery_candidates c WHERE c.venue_id=? AND c.id=COALESCE(
              (SELECT candidate_id FROM discovery_candidate_identities WHERE venue_id=? AND identity_key=?),
              (SELECT id FROM discovery_candidates WHERE venue_id=? AND identity_key=?))
            """,venue,venue,identity,venue,identity);
    }
    private static boolean containsCandidate(List<Map<String,Object>> rows,Map<String,Object> candidate) {
        return rows.stream().anyMatch(row -> Objects.equals(row.get("id"),candidate.get("id")));
    }
    private static boolean untouchedOpen(Map<String,Object> row) {
        return "AUTOMATIC".equals(row.get("decision_origin")) && row.get("calendar_entry_id")==null
            && row.get("party_id")==null && List.of("NEEDS_REVIEW","NEEDS_INQUIRY","READY").contains(row.get("status"))
            && "NONE".equals(row.get("inquiry_status")) && Objects.toString(row.get("dm_text"),"").isBlank()
            && row.get("keyword_release_version")==null;
    }
    private void archiveOccurrence(Map<String,Object> shadow,String canonical,String venue,String operation) {
        String id=(String)shadow.get("id");
        // Preserve all existing decisions, observations and alerts; never archive
        // a row with an editorially handled change or a replacement association.
        int updated=store.jdbc().update("""
            UPDATE discovery_candidates SET previous_status=status,status='DUPLICATE',
              reason=?,automatic_reason=?,updated_at=now(),evaluated_at=now(),last_evaluation_id=?
            WHERE id=? AND NOT EXISTS(SELECT 1 FROM event_changes x WHERE x.candidate_id=?
              AND (x.state<>'OPEN' OR x.inquiry_status<>'NONE' OR x.dm_text<>'' OR x.answer<>''))
              AND NOT EXISTS(SELECT 1 FROM event_cancellations x WHERE x.replacement_candidate_id=?)
            """,OCCURRENCE_DUPLICATE+": "+canonical,OCCURRENCE_DUPLICATE,operation,id,id,id);
        if(updated==0) return;
        store.jdbc().update("UPDATE discovery_candidate_identities SET candidate_id=? WHERE venue_id=? AND candidate_id=?",canonical,venue,id);
        store.jdbc().update("INSERT INTO discovery_candidate_identities(venue_id,identity_key,candidate_id) VALUES (?,?,?) ON CONFLICT DO NOTHING",venue,shadow.get("identity_key"),canonical);
        store.audit(id,(String)shadow.get("status"),operation,(String)shadow.get("matching_class"));
    }
    private static String candidateFingerprint(EventExtractor.Event event) {
        return EventNormalizer.hash(event.title()+event.starts()+event.state()+event.evidence()+(event.sourceCategories().isEmpty()?"":"|"+event.sourceCategories().stream().sorted().distinct().toList()));
    }
    public void process(Venue venue,String sourceId,EventExtractor.Event sourceEvent,List<@NonNull PartySeries> known,
            Map<String,List<String>> aliases,List<String> genres,boolean approved,String operation) {
        process(venue,sourceId,sourceEvent,known,aliases,genres,approved,operation,List.of());
    }
    public void process(Venue venue,String sourceId,EventExtractor.Event sourceEvent,List<@NonNull PartySeries> known,
            Map<String,List<String>> aliases,List<String> genres,boolean approved,String operation,List<DiscoveryBatchMerger.@NonNull Input> origins) {
        var event=EventPrivacy.safe(sourceEvent);
        store.jdbc().execute("SELECT pg_advisory_xact_lock(73624602)");
        String url;
        try { url=SafeUrls.parse(event.url()).toString(); }
        catch (IllegalArgumentException e) { url=store.jdbc().queryForObject("SELECT url FROM discovery_sources WHERE id=?",String.class,sourceId); }
        String identity=EventNormalizer.hash(event.identity().isBlank() ? EventNormalizer.text(event.title())+"|"+event.starts() : event.identity());
        String fingerprint=candidateFingerprint(event);
        var dates=event.starts().stream().map(EventNormalizer::date).distinct().toList();
        LocalDate date=dates.size()==1 ? dates.getFirst() : null;
        if(origins.isEmpty()) reconcileConcertListingShadows(venue,sourceId,event,date,fingerprint,operation);
        else if(PartyOnlyPolicy.concert(event)) for(var origin:origins) {
            // Approved detail pages may become the canonical candidate after a redirect.
            // Reconcile each independently corroborated listing in its own source only.
            var observation=EventPrivacy.safe(origin.event());
            reconcileConcertListingShadows(venue,origin.sourceId(),observation,EventChangeMonitor.date(observation),
                candidateFingerprint(observation),operation);
        }
        List<Map<String,Object>> previous=byIdentity(venue.getId(),identity);
        List<Map<String,Object>> exact=date==null ? List.of() : store.jdbc().queryForList(
            "SELECT c.*,s.approved AS source_approved FROM discovery_candidates c JOIN discovery_sources s ON s.id=c.source_id WHERE c.venue_id=? AND c.event_date=?",venue.getId(),date)
            .stream().filter(c -> !"DUPLICATE".equals(c.get("status")) && DiscoveryBatchMerger.sameExactOccurrence(evaluator.event(c),event)).toList();
        // Keep the existing identity unless a matching protected record already
        // owns the occurrence. A conflicting verification must not create another row.
        if (!exact.isEmpty() && (previous.isEmpty() || containsCandidate(exact,Objects.requireNonNull(previous.getFirst())))) {
            var selected=exact.stream().min(Comparator.<Map<String,Object>>comparingInt(c -> untouchedOpen(c) ? 1 : 0)
                .thenComparingInt(c -> Boolean.TRUE.equals(c.get("source_approved")) ? 0 : 1)
                .thenComparing(c -> (String)c.get("id"))).orElseThrow();
            previous=List.of(selected);
            for(var shadow:exact) if(!Objects.equals(shadow.get("id"),selected.get("id")) && untouchedOpen(shadow)
                && (Boolean.TRUE.equals(selected.get("source_approved")) || !Boolean.TRUE.equals(shadow.get("source_approved"))))
                archiveOccurrence(shadow,(String)selected.get("id"),venue.getId(),operation);
        }
        // A resolved year changes the fallback hash. Reuse only an unambiguous source/day occurrence.
        if(previous.isEmpty() && date!=null) {
            List<Map<String,Object>> matches=new ArrayList<>();boolean unknownRelative=false;
            for(var candidate:store.jdbc().queryForList("SELECT * FROM discovery_candidates WHERE venue_id=? AND source_id=? AND title=?",venue.getId(),sourceId,event.title())) {
                var before=evaluator.event(candidate);
                if(before.starts().isEmpty() || before.starts().stream().anyMatch(start -> EventNormalizer.date(start)!=null)) continue;
                LocalDate observedOn=null;
                if(before.starts().stream().anyMatch(start -> List.of("HEUTE","MORGEN").contains(start.trim().toUpperCase(Locale.ROOT)))) {
                    var observations=store.jdbc().queryForList("SELECT (observed_at AT TIME ZONE 'Europe/Berlin')::date AS day FROM discovery_observations WHERE candidate_id=? AND source_id=? AND event_data::jsonb->'starts' = ?::jsonb->'starts' ORDER BY observed_at DESC,id DESC LIMIT 1",candidate.get("id"),sourceId,evaluator.raw(before));
                    if(!observations.isEmpty() && Objects.requireNonNull(observations.getFirst()).get("day") instanceof java.sql.Date day) observedOn=day.toLocalDate();
                    else unknownRelative=true;
                }
                if(GermanProgramText.sameUndatedOccurrence(before,date,observedOn)) matches.add(candidate);
            }
            if(matches.size()>1 || matches.isEmpty() && unknownRelative) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Discovery occurrence {} has ambiguous undated predecessors; no new automatic candidate",event.title());
                return;
            }
            if(matches.size()==1) previous=matches;
        }
        // The same event can be exposed as JSON-LD, a text list and a detail URL.
        if (previous.isEmpty() && date!=null && !evaluator.verification(event,venue.getId(),venue.getName()).conflicting()) {
            var sameOccurrence=store.jdbc().queryForList("SELECT * FROM discovery_candidates WHERE venue_id=? AND event_date=?",venue.getId(),date)
                .stream().filter(c -> !archivedOccurrence(c) && !EventNormalizer.distinctTimedOccurrences(evaluator.event(c),event)
                    && (EventMatcher.nameMatches(event.title(),(String)c.get("title")) || EventMatcher.nameMatches((String)c.get("title"),event.title()))).toList();
            if (!sameOccurrence.isEmpty()) previous=List.of(sameOccurrence.stream().min(
                Comparator.<Map<String,Object>,Integer>comparing(c -> "AUTOMATIC".equals(c.get("decision_origin")) ? 1 : 0)
                    .thenComparing(c -> (String)c.get("id"))).orElseThrow());
        }
        if(!previous.isEmpty() && date!=null) {
            var prior=Objects.requireNonNull(previous.getFirst());
            // An editor may correct the calendar date independently of source evidence.
            // Only automatic rows use the persisted day to survive geography enrichment.
            var priorDay="AUTOMATIC".equals(prior.get("decision_origin")) && prior.get("event_date") instanceof java.sql.Date storedDay
                ? storedDay.toLocalDate() : EventChangeMonitor.date(evaluator.event(prior));
            if(priorDay!=null && !priorDay.equals(date) && prior.get("calendar_entry_id")==null
                && ("AUTOMATIC".equals(prior.get("decision_origin")) || List.of("REJECTED","IGNORED").contains(prior.get("status"))) && EventLifecycle.signal(event).equals("ACTIVE")) {
                identity=EventNormalizer.hash("edition|"+EventChangeMonitor.identity(event)+"|"+date);
                previous=byIdentity(venue.getId(),identity);
            }
        }
        Map<String,Object> old=previous.isEmpty() ? null : previous.getFirst();
        if(old!=null) store.jdbc().update("UPDATE discovery_candidates SET last_seen_at=now() WHERE id=?",old.get("id"));
        // A reused official URL/UID may now advertise an entirely different party. Keep both candidates.
        if(old!=null && old.get("calendar_entry_id")!=null && !EventMatcher.nameMatches(event.title(),(String)old.get("title"))) {
            identity=EventNormalizer.hash("replacement|"+old.get("id")+"|"+EventNormalizer.text(event.title())+"|"+date);
            var replacement=byIdentity(venue.getId(),identity);
            old=replacement.isEmpty() ? null : replacement.getFirst();
        }
        // Unapproved observations remain available to monitoring; they must not
        // replace the candidate's already approved source or editorial decision.
        if (old!=null && !approved && Boolean.TRUE.equals(store.jdbc().queryForObject(
                "SELECT approved FROM discovery_sources WHERE id=?",Boolean.class,old.get("source_id")))) return;
        if (old!=null) store.jdbc().update("INSERT INTO discovery_candidate_identities(venue_id,identity_key,candidate_id) VALUES (?,?,?) ON CONFLICT DO NOTHING",venue.getId(),identity,old.get("id"));
        // Includes ambiguous legacy reviews: uncertainty about provenance never permits overwriting them.
        if (old!=null && (!"AUTOMATIC".equals(old.get("decision_origin")) || "REJECTED".equals(old.get("status")))) {
            // A review of status/assignment without a date must not freeze missing source data.
            // Existing dates and calendar entries remain authoritative; no import follows this path.
            boolean supplementDate=date!=null && old.get("event_date")==null && old.get("calendar_entry_id")==null
                && "MANUAL".equals(old.get("decision_origin")) && List.of("NEEDS_REVIEW","NEEDS_INQUIRY").contains(old.get("status"))
                && evaluator.verification(event,venue.getId(),venue.getName()).sufficient() && EventLifecycle.signal(event).equals("ACTIVE");
            if (supplementDate || !fingerprint.equals(old.get("fingerprint")) || !EventMatcher.VERSION.equals(old.get("matcher_version"))) {
                var technical=evaluator.evaluate(event,venue.getId(),venue.getName(),approved,new DiscoveryEvaluationService.Rules(known,aliases,genres));
                store.jdbc().update("""
                    UPDATE discovery_candidates SET raw_event=?,fingerprint=?,evidence=?,source_url=?,automatic_reason=?,matching_class=?,
                    matcher_version=?,evaluated_at=now(),last_evaluation_id=?,event_date=COALESCE(event_date,?),updated_at=now() WHERE id=?
                    """,evaluator.raw(event),fingerprint,event.evidence(),url,technical.reason(),technical.classification(),EventMatcher.VERSION,operation,supplementDate ? date : null,old.get("id"));
                store.technicalAudit((String)old.get("id"),(String)old.get("matching_class"),operation);
            }
            return;
        }
        if (old!=null && old.get("calendar_entry_id")!=null
                && (EventChangeMonitor.classify(evaluator.event(old),event,false)==null
                    || !sourceId.equals(old.get("source_id")) && compatibleFallback(evaluator.event(old),event,venue.getName())
                    && !Boolean.TRUE.equals(store.jdbc().queryForObject("SELECT EXISTS(SELECT 1 FROM event_changes WHERE candidate_id=? AND blocks_publication)",Boolean.class,old.get("id"))))) {
            store.jdbc().update("UPDATE discovery_candidates SET raw_event=?,fingerprint=?,evidence=?,source_url=?,updated_at=now() WHERE id=?",
                evaluator.raw(event),fingerprint,event.evidence(),url,old.get("id"));
            return;
        }
        if (old!=null && fingerprint.equals(old.get("fingerprint")) && old.get("calendar_entry_id")!=null) return;
        var match=evaluator.evaluate(event,venue.getId(),venue.getName(),approved,new DiscoveryEvaluationService.Rules(known,aliases,genres));
        // Alias/source/calendar changes can alter the result without changing the event bytes.
        if (old!=null && fingerprint.equals(old.get("fingerprint")) && EventMatcher.VERSION.equals(old.get("matcher_version"))
                && match.status().equals(old.get("status")) && Objects.equals(match.partyId(),old.get("party_id"))
                && match.reason().equals(old.get("reason"))) return;
        var times=event.starts().stream().map(EventNormalizer::time).distinct().toList();
        LocalTime time=times.size()==1 ? times.getFirst() : null;
        String status=match.status(), reason=match.reason();
        if (old!=null && old.get("calendar_entry_id")!=null) {
            status="NEEDS_REVIEW";reason="Änderung an bereits übernommenem Event: "+reason;
        }
        String id=old==null ? UUID.randomUUID().toString() : (String)old.get("id");
        String stableIdentity=old==null ? identity : (String)old.get("identity_key");
        store.jdbc().update("""
            INSERT INTO discovery_candidates(id,venue_id,source_id,identity_key,fingerprint,title,source_url,event_date,start_time,evidence,status,reason,party_id,
             matching_class,automatic_reason,matcher_version,evaluated_at,previous_status,last_evaluation_id,raw_event)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now(),?,?,?) ON CONFLICT(venue_id,identity_key) DO UPDATE SET
             source_id=excluded.source_id,fingerprint=excluded.fingerprint,title=excluded.title,source_url=excluded.source_url,event_date=excluded.event_date,
             start_time=excluded.start_time,evidence=excluded.evidence,status=excluded.status,reason=excluded.reason,party_id=excluded.party_id,
             matching_class=excluded.matching_class,automatic_reason=excluded.automatic_reason,matcher_version=excluded.matcher_version,
             evaluated_at=now(),previous_status=excluded.previous_status,last_evaluation_id=excluded.last_evaluation_id,raw_event=excluded.raw_event,updated_at=now()
            """,id,venue.getId(),sourceId,stableIdentity,fingerprint,event.title(),url,date,time,event.evidence(),status,reason,match.partyId(),
             match.classification(),match.reason(),EventMatcher.VERSION,old==null ? null : old.get("status"),operation,evaluator.raw(event));
        store.jdbc().update("INSERT INTO discovery_candidate_identities(venue_id,identity_key,candidate_id) VALUES (?,?,?) ON CONFLICT DO NOTHING",venue.getId(),identity,id);
        keywords.remember(id,event);
        store.jdbc().update("UPDATE discovery_candidates SET last_seen_at=now() WHERE id=?",id);
        if(!keywords.unchangedDecision(old,event,status,reason)) store.audit(id,old==null ? null : (String)old.get("status"),operation,old==null ? null : (String)old.get("matching_class"));
        if (match.partyId()!=null && date!=null && !status.equals("IGNORED")) {
            var conflict=evaluator.calendarConflict(event,venue.getId(),match.partyId(),date,id);
            if(conflict!=null && conflict.entryId()!=null) {
                int linked=store.jdbc().update("UPDATE discovery_candidates SET calendar_entry_id=?,status=?,reason=? WHERE id=? AND calendar_entry_id IS NULL",conflict.entryId(),status.equals("DUPLICATE") ? "IMPORTED" : "NEEDS_REVIEW",status.equals("DUPLICATE") ? "Mit bestehendem Kalendereintrag verknüpft" : "Quellenänderung zu bestehendem Kalendereintrag prüfen",id);
                if(linked>0) store.audit(id,status,operation);
            }
        }
        if (old==null && operation!=null) monitor.record(id,sourceId,event,operation);
        if (status.equals("READY")) importer.importCandidate(id,match.partyId(),date,false);
    }
}
