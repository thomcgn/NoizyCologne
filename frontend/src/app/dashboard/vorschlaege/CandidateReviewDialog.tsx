"use client";
import { useRef, useState } from "react";
import Link from "next/link";
import { calendarEntryHref } from "../kalender/calendarNavigation";
import DashboardModal from "../DashboardModal";
import ActionFeedback, { CompatibleActionLabel, type ActionFeedbackKind } from "../ActionFeedback";
import { useDirtyGuard } from "../useDirtyGuard";
import StandardGenreSelector, { useActiveGenres } from "../StandardGenreSelector";
import { type RecurrenceRule, useCatalog } from "../CatalogProvider";
import { SourceEvidence } from "../SourceOverview";
import CandidateAssessment from "./CandidateAssessment";
import { discoveryApi as api } from "./discoveryApi";
import { canApprovePortfolio, displayCandidateDate, sourceLink } from "./discoveryPresentation";
import type { Candidate } from "./discoveryTypes";
const field = "mt-1 w-full rounded-lg border border-white/20 bg-neutral-900 p-3";
const button = "discovery-button";
const labels: Record<string,string> = {NEEDS_REVIEW: "Angaben prüfen", NEEDS_INQUIRY: "Rückfragen nötig", IMPORTED: "Übernommen", REJECTED: "Abgelehnt", DUPLICATE: "Dublette", IGNORED: "Ignoriert", READY: "Bereit zur Übernahme", NONE: "Keine Rückfrage", PREPARED: "Rückfrage vorbereitet", SENT: "Rückfrage gesendet (manuell)", ANSWERED: "Antwort erhalten"};
export default function CandidateReviewDialog({ candidate, currentCandidate, busy, error, action, onClose, setNotice }: {
 candidate: Candidate; currentCandidate: Candidate | null; busy: boolean; error: string;
 action: (work: () => Promise<void>) => Promise<void>; onClose: () => void; setNotice: (value: string) => void;
}) {
 const { parties, venues, reloadEntries, reloadParties, reloadDrafts } = useCatalog();
 const [importedId,setImportedId] = useState(candidate.calendar_entry_id);
 const confirmedImport = useRef(candidate.calendar_entry_id);
 const importInFlight = useRef(false);
 const [refreshing,setRefreshing] = useState(false);
 const [refreshError,setRefreshError] = useState("");
 const [dialogFeedback,setDialogFeedback] = useState<{kind:ActionFeedbackKind;message:string} | null>(null);
 const [savedRevision,setSavedRevision] = useState(0);
 const calendarEntryId = importedId || currentCandidate?.calendar_entry_id || candidate.calendar_entry_id;
 const [origins,setOrigins] = useState<{url:string;source_kind:string;event_data:string}[]>([]);
 const [portfolioStartTime,setPortfolioStartTime] = useState("");
 const [recurrenceKind,setRecurrenceKind] = useState<"none"|"weekly"|"monthly_weekday"|"other">("none");
 const [recurrenceWeekday,setRecurrenceWeekday] = useState(5);
 const [recurrenceOccurrence,setRecurrenceOccurrence] = useState(1);
 const [recurrenceLocation,setRecurrenceLocation] = useState("");
 const [recurrenceStart,setRecurrenceStart] = useState("");
 const [recurrenceNote,setRecurrenceNote] = useState("");
 const fixedRecurrence = recurrenceKind === "weekly" || recurrenceKind === "monthly_weekday";
 const recurrence: RecurrenceRule | null = recurrenceKind === "none" ? null : recurrenceKind === "other" ? {kind:"other",description:recurrenceNote.trim()} : recurrenceKind === "weekly" ? {kind:"weekly",weekday:recurrenceWeekday,locationId:recurrenceLocation,startDate:recurrenceStart} : {kind:"monthly_weekday",weekday:recurrenceWeekday,occurrence:recurrenceOccurrence,locationId:recurrenceLocation,startDate:recurrenceStart};
 const { genres: availableGenres, loading: genresLoading, error: genresError } = useActiveGenres();
 const [portfolioGenres,setPortfolioGenres] = useState<string[] | null>(null);
 const [createdParty,setCreatedParty] = useState<{id:string;name:string;standardGenres:string[]} | null>(null);
 const genreCoverage = (currentCandidate ?? candidate).genreCoverage;
 const recognizedNames = new Set([...(genreCoverage?.sourceNames ?? []), ...(genreCoverage?.suggestedStandardGenres ?? [])]);
 const recognizedPortfolioGenres = availableGenres.filter(genre => recognizedNames.has(genre.displayName)
   && availableGenres.filter(item => item.displayName === genre.displayName).length === 1).map(genre => genre.displayName);
 const selectedPortfolioGenres = portfolioGenres ?? recognizedPortfolioGenres;
 const suggestedSeriesName = (currentCandidate ?? candidate).suggestedSeriesName ?? candidate.title;
 const [editedPortfolioName,setPortfolioName] = useState<string | null>(null);
 const portfolioName = editedPortfolioName ?? suggestedSeriesName.slice(0,200);
 const [venueId,setVenueId] = useState(candidate.venue_id ?? "");
 const needsVenue = !candidate.venue_id;
 const [party,setParty] = useState(candidate.party_id ?? "");
 const [date,setDate] = useState(candidate.event_date ?? "");
 const [status,setStatus] = useState(["NEEDS_REVIEW","NEEDS_INQUIRY","REJECTED","DUPLICATE"].includes(candidate.status) ? candidate.status : "NEEDS_REVIEW");
 const [inquiry,setInquiry] = useState(candidate.inquiry_status);
 const [dm,setDm] = useState(candidate.dm_text);
 const [rememberName,setRememberName] = useState(false);
 const [seriesAlias,setSeriesAlias] = useState(suggestedSeriesName.slice(0,200));
 const dialogParties = createdParty && !parties.some(item => item.id === createdParty.id) ? [...parties, createdParty] : parties;
 const selectedStandards=dialogParties.find(item => item.id === party)?.standardGenres ?? currentCandidate?.genreCoverage?.standardNames ?? [];
 const reviewSignature = JSON.stringify({ party, date, status, inquiry, dm, venueId, rememberName, seriesAlias,
   editedPortfolioName, portfolioStartTime, portfolioGenres, recurrence, createdPartyId: createdParty?.id ?? null });
 const dirtyGuard = useDirtyGuard(reviewSignature, `${candidate.id}-${savedRevision}`);
 const importBlockers = (currentCandidate ?? candidate).assessment?.importBlockers ?? [];
 function setCandidate(value: Candidate | null) { if (value === null) onClose(); }
 async function save() { await api(`/candidates/${candidate.id}`,"PUT",{partyId: party || null,date: date || null,status,inquiryStatus: inquiry,dmText: dm,...(needsVenue ? {venueId:venueId || null} : {})}); }
 async function refreshImportedViews() {
   if (refreshing || !(confirmedImport.current || calendarEntryId)) return;
   setRefreshing(true); setRefreshError("");
   try {
     const reloads = [
       {name: "Kalender", run: () => reloadEntries({throwOnError: true})},
       {name: "Redaktion", run: () => reloadDrafts({throwOnError: true})},
       {name: "Portfolio", run: () => reloadParties({throwOnError: true})},
     ];
     const results = await Promise.allSettled(reloads.map(item => Promise.resolve().then(item.run)));
     const failed = reloads.filter((_, index) => results[index]?.status === "rejected").map(item => item.name);
     if (failed.length) {
       const message = `Kalenderimport ist bestätigt. Noch nicht aktualisiert: ${failed.join(", ")}. Bitte die Ansichten erneut laden.`;
       setRefreshError(message);
       setDialogFeedback({kind: "partial", message});
     } else {
       const message = "Termin bestätigt und in den Kalender übernommen. Ansichten aktualisiert.";
       setNotice(message);
       setDialogFeedback({kind: "success", message});
     }
   } finally {setRefreshing(false);}
 }
 async function confirmImport() {
   if (busy || importInFlight.current || confirmedImport.current || calendarEntryId) return;
   if (importBlockers.length) {
     setDialogFeedback({kind: "error", message: `Termin nicht übernommen: ${importBlockers.join("; ")}`});
     return;
   }
   importInFlight.current = true;
   setDialogFeedback(null);
   try {
     const result = await api<{calendarEntryId:string}>(`/candidates/${candidate.id}/confirm`,"POST",{partyId:party,date,inquiryStatus:inquiry,dmText:dm,seriesAlias:rememberName ? seriesAlias.trim() : null,...(needsVenue ? {venueId:venueId || null} : {})});
     if (typeof result?.calendarEntryId !== "string" || !result.calendarEntryId.trim()) throw new Error("Kalenderimport wurde nicht bestätigt. Bitte den Vorschlag erneut prüfen.");
     // The confirmed mutation survives any later catalogue or overview refresh failure.
     confirmedImport.current = result.calendarEntryId;
     setImportedId(result.calendarEntryId);
     setSavedRevision(value => value + 1);
     setNotice("Termin bestätigt und in den Kalender übernommen.");
     setDialogFeedback({kind: "partial", message: "Termin bestätigt und in den Kalender übernommen. Ansichten werden aktualisiert …"});
     await refreshImportedViews();
   } finally {importInFlight.current = false;}
 }

 return (
    <DashboardModal variant="drawer" protectChanges dirtyGuard={dirtyGuard} busy={busy || refreshing} open={!!candidate} onClose={() => setCandidate(null)} title={candidate?.title ?? "Discovery prüfen"}>
      {candidate && <div className="space-y-4">
        {error && <p role="alert" className="text-red-400">{error}</p>}
        {dialogFeedback && <ActionFeedback kind={dialogFeedback.kind}>{dialogFeedback.message}</ActionFeedback>}
        <p>{candidate.venue_name} · {candidate.reason}</p>
        <p><strong>Termin:</strong> {displayCandidateDate(currentCandidate ?? candidate)}</p>
        <details><summary>Technische Bewertung</summary><p className="text-sm">Entscheidungsursprung: {candidate.decision_origin} · {candidate.matching_class}<br />Regelversion: {candidate.matcher_version} · Bewertet: {candidate.evaluated_at ?? "Noch nicht versioniert"}</p>
        {candidate.automatic_reason && <p className="text-sm">Technische Entscheidung: {candidate.automatic_reason}</p>}</details>
        {currentCandidate?.assessment && <CandidateAssessment assessment={currentCandidate.assessment} detailed />}
        {currentCandidate?.genreCoverage && <section aria-label="Genregrundlage" className="space-y-2 text-sm"><p><strong>Genres aus Veranstaltungsquelle:</strong> {(currentCandidate.genreCoverage.sourceNames ?? currentCandidate.genreCoverage.names).join(", ") || "Keine Eventgenres belegt."}</p>{((currentCandidate.assessment && currentCandidate.assessment.recognition.status !== "NONE") || party) && <p><strong>Standardgenres der bekannten Partyreihe:</strong> {selectedStandards.join(", ") || "Keine hinterlegt."}</p>}{currentCandidate.genreCoverage.basis === "STANDARD" ? <p>Genregrundlage: hinterlegte Standardgenres. Fehlende Eventgenres ändern die bekannte Zuordnung nicht.</p> : currentCandidate.genreCoverage.total > 0 ? <p>Genreübereinstimmung: {currentCandidate.genreCoverage.matched} von {currentCandidate.genreCoverage.total} erkannten Eventgenres passen zum aktiven Portfolio ({currentCandidate.genreCoverage.percent} %).</p> : <p>Keine Eventgenres für eine Prozentberechnung belegt.</p>}</section>}
        {!party && !createdParty && canApprovePortfolio(currentCandidate ?? candidate) && <fieldset className="space-y-2 rounded-lg border p-3"><legend>Neue Partyreihe einmalig freigeben</legend><label className="block">Standard-Startuhrzeit (24 Stunden)<input type="time" step={60} required className={field} value={portfolioStartTime} onChange={event=>setPortfolioStartTime(event.target.value)} /></label><label className="block">Name im Portfolio<input className={field} value={portfolioName} maxLength={200} onChange={e=>setPortfolioName(e.target.value)} /></label>
          <p>Namensvorschlag bitte prüfen: Wechselnde DJs, Gäste und Line-ups gehören nicht zum dauerhaften Reihennamen. Bei uneindeutigen Titeln den Stammnamen selbst eingeben. Der Originaltitel bleibt beim Kalendertermin erhalten.</p>
          <p>{portfolioGenres !== null ? "Genreauswahl manuell angepasst." : genresLoading ? "Erkannte Genres werden mit dem aktiven Katalog abgeglichen …" : recognizedPortfolioGenres.length ? `${recognizedPortfolioGenres.length} erkannte Genres aus dem aktiven Katalog vorausgewählt.` : "Keine erkannten Genres aus dem aktiven Katalog vorhanden."} Bitte die Standardgenres der Reihe prüfen und bei Bedarf ergänzen. Die manuelle Aufnahme ist unabhängig vom automatischen Genre-Matching.</p>
          <StandardGenreSelector genres={availableGenres} loading={genresLoading} error={genresError} value={selectedPortfolioGenres} onChange={setPortfolioGenres} disabled={busy} />
          <fieldset className="space-y-2"><legend>Bestätigter Turnus der Partyreihe</legend>
            <label className="block">Wiederholung<select className={field} value={recurrenceKind} disabled={busy} onChange={event=>setRecurrenceKind(event.target.value as typeof recurrenceKind)}><option value="none">Kein fester Turnus</option><option value="weekly">Wöchentlich</option><option value="monthly_weekday">Monatlich nach Wochentag</option><option value="other">Andere / noch unklare Regel</option></select></label>
            {fixedRecurrence && <>
              {recurrenceKind === "monthly_weekday" && <label className="block">Woche im Monat<select className={field} value={recurrenceOccurrence} disabled={busy} onChange={event=>setRecurrenceOccurrence(Number(event.target.value))}>{[1,2,3,4,-1].map(value=><option key={value} value={value}>{value === -1 ? "Letzte" : `${value}.`}</option>)}</select></label>}
              <label className="block">Wochentag<select className={field} value={recurrenceWeekday} disabled={busy} onChange={event=>setRecurrenceWeekday(Number(event.target.value))}>{["Sonntag","Montag","Dienstag","Mittwoch","Donnerstag","Freitag","Samstag"].map((name,value)=><option key={value} value={value}>{name}</option>)}</select></label>
              <label className="block">Bestätigte Turnus-Location<select className={field} required value={recurrenceLocation} disabled={busy} onChange={event=>setRecurrenceLocation(event.target.value)}><option value="">Bitte ausdrücklich bestätigen</option>{venues.map(venue=><option key={venue.id} value={venue.id}>{venue.name}</option>)}</select></label>
              <label className="block">Planung ab Datum<input type="date" required className={field} value={recurrenceStart} disabled={busy} onChange={event=>setRecurrenceStart(event.target.value)} /></label>
              <p>Drei Monate im Voraus als „Geplant – nicht bestätigt“. Der Turnus allein bestätigt keine Veranstaltung und erlaubt keine Veröffentlichung.</p>
            </>}
            {recurrenceKind === "other" && <label className="block">Regel beschreiben<input className={field} value={recurrenceNote} disabled={busy} onChange={event=>setRecurrenceNote(event.target.value)} /><span>Unklare Regeln erzeugen keine Termine.</span></label>}
          </fieldset>
          <p>Die Partyreihe wird angelegt und diesem Vorschlag zugeordnet. Feste Turnusregeln erzeugen nur unbestätigte Plantermine. Die konkrete Veranstaltung wird erst über „Termin bestätigen &amp; eintragen“ mit gültigem Datum und bestätigter Location bestätigt.</p>
          <button type="button" className={`${button} discovery-button-primary`} disabled={busy || genresLoading || !!genresError || !portfolioName.trim() || !portfolioStartTime || (fixedRecurrence && (!recurrenceLocation || !recurrenceStart)) || (recurrenceKind === "other" && !recurrenceNote.trim())} onClick={()=>void action(async()=>{const result=await api<{partyId:string}>(`/candidates/${candidate.id}/portfolio`,"POST",{name:portfolioName,defaultStartTime:portfolioStartTime,standardGenres:selectedPortfolioGenres,...(recurrence ? {recurrence} : {}),seriesAlias:rememberName ? seriesAlias.trim() : null});if(!result?.partyId) throw new Error("Die Partyreihe wurde nicht bestätigt. Bitte den Vorschlag erneut prüfen.");setCreatedParty({id:result.partyId,name:portfolioName,standardGenres:selectedPortfolioGenres});setParty(result.partyId);setSavedRevision(value => value + 1);setNotice("Partyreihe angelegt und zugeordnet. Termin bitte weiter prüfen.");setDialogFeedback({kind:"partial",message:"Partyreihe angelegt und zugeordnet. Termin bitte weiter prüfen."});await reloadParties();if(fixedRecurrence) await reloadEntries();})}>{<CompatibleActionLabel legacy="Ins Portfolio übernehmen">Partyreihe anlegen</CompatibleActionLabel>}</button></fieldset>}
        <details><summary>Quellen und Angaben vergleichen</summary><button type="button" className={button} disabled={busy} onClick={()=>void action(async()=>{const rows=await api(`/candidates/${candidate.id}/sources`);setOrigins(Array.isArray(rows)?rows:[]);})}>Quellenbelege laden</button><SourceEvidence origins={origins} /></details>
        <a href={sourceLink(candidate.source_url)} target="_blank" rel="noreferrer" className="underline">Quellseite öffnen</a>
        {needsVenue && <label className="block">Veranstaltungsort zuordnen<p className="text-sm">Angabe aus der Quelle: {candidate.reported_location || "Kein eindeutiger Veranstaltungsort angegeben"}. Die Plattform ist keine Location.</p><select className={field} value={venueId} onChange={e=>setVenueId(e.target.value)}><option value="">Bitte ausdrücklich wählen</option>{venues.map(venue=><option key={venue.id} value={venue.id}>{venue.name}</option>)}</select></label>}
        <label className="block">Partyreihe zuordnen<select className={field} value={party} onChange={e => setParty(e.target.value)}><option value="">Bitte wählen</option>{dialogParties.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}</select></label>
        <label className="block">Korrigiertes / bestätigtes Datum<input className={field} type="date" value={date} onChange={e => setDate(e.target.value)} /></label>
        <fieldset className="space-y-2 rounded-lg border p-3"><legend>Erkennung künftiger Ausgaben</legend><p>Die Zuordnung gilt für diese Partyreihe. Bekannte Namen und vorhandene Aliase werden wiederverwendet; andere Veranstaltungen der Location bleiben prüfpflichtig.</p><label className="flex items-start gap-2"><input type="checkbox" checked={rememberName} onChange={e => setRememberName(e.target.checked)} />Zusätzlich eine wiederverwendbare Namensvariante bestätigen</label>{rememberName && <label className="block">Wiederverwendbarer Reihenname<input className={field} value={seriesAlias} maxLength={200} onChange={e => setSeriesAlias(e.target.value)} /><span className="text-sm">Nur den belegten Reihennamen eingeben. Einmalige Specials, Daten und Line-ups weglassen. Speicherung erfolgt zusammen mit der erfolgreichen Übernahme.</span></label>}</fieldset>
        <label className="block">Prüfstatus<select className={field} value={status} onChange={e => setStatus(e.target.value)}>{["NEEDS_REVIEW","NEEDS_INQUIRY","REJECTED","DUPLICATE"].map(s => <option key={s} value={s}>{labels[s]}</option>)}</select></label>
        <details><summary>Quellenangaben</summary><pre className="max-h-48 overflow-auto whitespace-pre-wrap break-words text-sm">{candidate.evidence}</pre></details>
        <details open={inquiry !== "NONE"}><summary>Instagram-Rückfrage</summary>
          <button disabled={busy} className={`${button} mt-3`} onClick={() => void action(async () => { const result = await api<{text: string}>(`/candidates/${candidate.id}/dm`); setDm(result.text); setInquiry("PREPARED"); await api(`/candidates/${candidate.id}`,"PUT",{partyId: party || null,date:date || null,status:"NEEDS_INQUIRY",inquiryStatus:"PREPARED",dmText:result.text}); setStatus("NEEDS_INQUIRY"); })}>DM vorbereiten</button>
          <label className="block mt-3">Rückfragetext<textarea className={field} rows={9} maxLength={12000} value={dm} onChange={e => setDm(e.target.value)} /></label>
          <div className="flex flex-wrap gap-2"><button className={button} disabled={!dm} onClick={() => void action(async () => { await navigator.clipboard.writeText(dm); setNotice("Text kopiert"); })}>Text kopieren</button>{candidate.instagram && /^[A-Za-z0-9._]+$/.test(candidate.instagram) && <a className={button} target="_blank" rel="noreferrer" href={`https://www.instagram.com/${candidate.instagram}/`}>Instagram-Profil öffnen</a>}</div>
          {!candidate.instagram && <p className="text-sm mt-2">Kein Instagram-Handle vorhanden. Den Text über einen passenden Kontaktweg verwenden.</p>}
          <label className="block mt-3">Rückfragestatus<select className={field} value={inquiry} onChange={e => setInquiry(e.target.value)}>{["NONE","PREPARED","SENT","ANSWERED"].map(s => <option key={s} value={s}>{labels[s]}</option>)}</select></label>
          <p className="text-sm mt-2">Nachrichten werden von dir in Instagram verschickt. Den Status anschließend manuell setzen.</p>
        </details>
        <div className="flex flex-wrap gap-2"><button disabled={busy || !!calendarEntryId} className={button} onClick={() => void action(async () => { setDialogFeedback(null); await save(); dirtyGuard.setClean(); setCandidate(null); setNotice("Bearbeitungsstand gespeichert. Kein Kalenderimport."); })}>{<CompatibleActionLabel legacy="Speichern">Änderungen speichern</CompatibleActionLabel>}</button><button disabled={busy || !!calendarEntryId || !party || !date || (needsVenue && !venueId) || ["REJECTED","DUPLICATE"].includes(status) || (rememberName && !seriesAlias.trim()) || !!currentCandidate?.calendar_entry_id || !!importBlockers.length} className={`${button} discovery-button-primary`} onClick={() => void action(confirmImport)}>{<CompatibleActionLabel legacy="Bestätigen & übernehmen">Termin bestätigen &amp; eintragen</CompatibleActionLabel>}</button></div>
        {calendarEntryId && <section aria-label="Gespeicherter Kalendereintrag" className="space-y-3 rounded-lg border p-3">
          <p role="status">Termin ist im Kalender gespeichert.{refreshing ? " Ansichten werden aktualisiert …" : ""}</p>
          {refreshError && <p role="alert">{refreshError}</p>}
          <div className="flex flex-wrap gap-2"><Link className={button} href={calendarEntryHref(calendarEntryId)}>Im Kalender anzeigen</Link>
            {(refreshError || error) && <button type="button" className={button} disabled={busy || refreshing} onClick={() => void action(refreshImportedViews)}>Ansichten erneut laden</button>}
          </div>
        </section>}
      </div>}
    </DashboardModal>
 );
}
