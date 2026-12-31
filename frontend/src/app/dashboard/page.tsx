"use client";
import Link from "next/link";
import { useCatalog } from "./CatalogProvider";
import WorkspaceIcon from "./WorkspaceIcon";

const upcomingDateFormatter = new Intl.DateTimeFormat("de-DE", {
  weekday: "long",
  day: "2-digit",
  month: "2-digit",
  year: "2-digit",
  timeZone: "UTC",
});

function formatUpcomingDate(date: string, startTime?: string) {
  // Calendar dates are civil dates and must not shift with the device's timezone.
  const formattedDate = upcomingDateFormatter.format(new Date(`${date}T00:00:00Z`)).replace(",", "");
  return startTime ? `${formattedDate} - ${startTime} Uhr` : formattedDate;
}

export default function DashboardPage() {
  const {parties, partiesLoading, partiesError, venues, venuesLoading, venuesError, actors, entries, entriesLoading, entriesError, reloadEntries, drafts, draftsLoading, draftsError} = useCatalog();
  const today = new Intl.DateTimeFormat("sv-SE", {timeZone: "Europe/Berlin"}).format(new Date());
  const upcoming = entries.filter(entry => entry.type === "event" && entry.date >= today).sort((a, b) => a.date.localeCompare(b.date));
  const review = drafts.filter(draft => draft.approvalNeedsReview || draft.publicationBlockers?.length);
  return <main className="cc-page"><header className="cc-page-heading"><p className="cc-eyebrow">NoizyCologne / Control Center</p><h1>Dein Arbeitsbereich</h1><p className="cc-description">Termine, Portfolio und Redaktion an einem Ort.</p></header>
    <div className="cc-overview-stats">{[["Anstehende Termine", entriesLoading || entriesError ? "–" : upcoming.length, "/dashboard/kalender"], ["Partyreihen", partiesLoading || partiesError ? "–" : parties.length, "/dashboard/partys"], ["Locations", venuesLoading || venuesError ? "–" : venues.length, "/dashboard/locations"], ["Entwürfe mit Prüfhinweis", draftsLoading || draftsError ? "–" : review.length, "/dashboard/redaktion"]].map(([label, count, href]) => <Link key={label} href={String(href)} className="cc-panel cc-stat"><span>{label}</span><strong>{count}</strong><WorkspaceIcon name="arrow" /></Link>)}</div>
    {review.length > 0 && <p className="cc-message">{review.length} {review.length === 1 ? "Redaktionsentwurf hat" : "Redaktionsentwürfe haben"} einen Prüfhinweis. <Link href="/dashboard/redaktion">In der Redaktion öffnen →</Link></p>}
    {(partiesError || venuesError || draftsError) && <p className="cc-message" role="alert">Einige Bereiche konnten nicht geladen werden. Bitte im jeweiligen Arbeitsbereich erneut versuchen.</p>}
    <div className="cc-overview-grid"><section className="cc-panel"><div className="cc-section-title"><h2>Nächste Termine</h2><Link href="/dashboard/kalender">Zum Kalender →</Link></div>{entriesLoading ? <p role="status">Termine werden geladen …</p> : entriesError ? <div role="alert"><p>{entriesError}</p><button className="cc-button" onClick={() => void reloadEntries()}>Erneut versuchen</button></div> : upcoming.length === 0 ? <p className="cc-empty">Noch keine anstehenden Termine. Lege einen Termin im Kalender an oder prüfe neue Reihen in Discovery.</p> : <ul className="cc-record-list">{upcoming.slice(0, 8).map(entry => <li key={entry.id}><Link href={`/dashboard/kalender?record=${encodeURIComponent(entry.id)}`}><strong>{entry.type === "event" ? parties.find(party => party.id === entry.partyId)?.name ?? "Partytermin" : "Termin"}</strong><span>{formatUpcomingDate(entry.date, entry.type === "event" ? entry.startTime : undefined)} · {venues.find(venue => venue.id === entry.locationId)?.name ?? "Location"}{entry.eventStatus === "CANCELLED" ? " · Abgesagt" : entry.eventStatus === "PLANNED" ? " · Geplant – nicht bestätigt" : ""}</span></Link></li>)}</ul>}</section><section className="cc-panel"><h2>Direkt weiterarbeiten</h2><div className="cc-quick-links">{[["Discovery", "Neue Reihen und Ausnahmefälle", "/dashboard/vorschlaege", "discovery"], ["Redaktion", "Entwürfe und Feed-Reihenfolge", "/dashboard/redaktion", "editorial"], ["Portfolio", `${actors.length} Akteure · Genres und Stammdaten`, "/dashboard/partys", "parties"]].map(([title, text, href, icon]) => <Link key={href} href={href}><WorkspaceIcon name={icon as "discovery" | "editorial" | "parties"} /><div><strong>{title}</strong><span>{text}</span></div><WorkspaceIcon name="arrow" /></Link>)}</div></section></div>
  </main>;
}
