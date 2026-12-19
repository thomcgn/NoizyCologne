import type { Candidate } from "./discoveryTypes";

export function isOpen(candidate: Candidate) {
  return !(candidate.special_source && candidate.geo_status && candidate.geo_status!=="INSIDE") && !candidate.calendar_entry_id && !["IMPORTED", "REJECTED", "DUPLICATE", "IGNORED"].includes(candidate.status);
}

export function isUnclear(candidate: Candidate) {
  return isOpen(candidate) && candidate.matching_class === "UNCLASSIFIABLE" && candidate.decision_origin === "AUTOMATIC" &&
    !candidate.party_id && !["PREPARED", "SENT"].includes(candidate.inquiry_status);
}

export function canApprovePortfolio(candidate: Candidate) {
  const assessment = candidate.assessment;
  return isOpen(candidate) && !candidate.party_id && candidate.title.length <= 200 &&
    assessment?.recognition.status === "NONE" && assessment.lifecycle === "ACTIVE";
}

export function isNewSeries(candidate: Candidate) {
  return !isUnclear(candidate) && !candidate.keywordWarning && canApprovePortfolio(candidate) && !!candidate.genreCoverage?.eligible && !candidate.assessment?.importBlockers.length && candidate.decision_origin === "AUTOMATIC" &&
    !["PREPARED", "SENT"].includes(candidate.inquiry_status) &&
    candidate.assessment?.verification.status === "VERIFIED" && !!candidate.event_date;
}

export function reviewReason(candidate: Candidate) {
  if (isUnclear(candidate)) return candidate.reason;
  if(candidate.keywordWarning) return candidate.keywordWarning;
  const assessment = candidate.assessment;
  if (["PREPARED", "SENT"].includes(candidate.inquiry_status)) return "Eine Rückfrage ist noch offen. Die Antwort bitte hier ergänzen.";
  if (assessment?.lifecycle && assessment.lifecycle !== "ACTIVE") return "Ein Hinweis auf eine Änderung oder Absage muss geklärt werden.";
  if (assessment?.importBlockers.length) return "Die Übernahme ist gesperrt. Bitte die Belege und Übernahmehindernisse prüfen.";
  if (assessment?.recognition.status === "COOPERATION") return "Kooperation erkannt: Für den Kalender bitte eine der beteiligten Reihen zuordnen.";
  if (assessment?.recognition.status === "AMBIGUOUS") return "Mehrere Partyreihen passen. Die richtige Zuordnung ist noch offen.";
  if (assessment?.verification.status === "CONFLICTING_DATA") return "Die Quellen nennen widersprüchliche Angaben zum Termin.";
  if (assessment?.verification.status === "SPECULATIVE") return "Der Termin ist noch nicht ausreichend durch die Quelle belegt.";
  if (!candidate.event_date || assessment?.verification.status === "MISSING_DATA") return "Für die Übernahme fehlen verlässliche Terminangaben.";
  if (candidate.title.length > 200) return "Der Titel ist zu lang für einen eindeutigen Portfolio-Alias. Bitte die Partyreihe im Portfolio prüfen.";
  if (candidate.decision_origin === "MANUAL") return "Eine manuelle Entscheidung bleibt geschützt. Bitte die Zuordnung oder Rückfrage abschließen.";
  if (!candidate.genreCoverage?.eligible && assessment?.recognition.status === "NONE") return "Die automatische Genre-Übereinstimmung liegt unter 50 %. Eine Partyreihe kann nach Prüfung manuell aufgenommen werden.";
  return "Die Quelle oder die Zuordnung muss vor der Übernahme bestätigt werden.";
}

export function sourceLink(value: string) {
  try { const url = new URL(value); return url.protocol === "https:" && !url.username && !url.password ? url.href : undefined; }
  catch { return undefined; }
}
export function sourceName(value: string) {
  const href = sourceLink(value);
  return href ? new URL(href).hostname.replace(/^www\./, "") : "Quelle nicht verfügbar";
}
export function displayDate(value: string | null) {
  return value ? new Date(`${value}T12:00:00Z`).toLocaleDateString("de-DE", { day: "2-digit", month: "long", year: "numeric", timeZone: "Europe/Berlin" }) : "Datum noch offen";
}

/** API times are Europe/Berlin local wall times, not browser-local timestamps. */
export function candidateStartTime(candidate: Candidate) {
  const verification = candidate.assessment?.verification;
  const raw = verification?.startTimes ?? (candidate.start_time ? [candidate.start_time] : []);
  const times = [...new Set(raw.filter(time => /^(?:[01]\d|2[0-3]):[0-5]\d(?::[0-5]\d(?:\.\d+)?)?$/.test(time)).map(time => time.slice(0, 5)))].sort();
  if (!times.length) return "Uhrzeit nicht belegt";
  if (times.length > 1) return `${times.join(" / ")} Uhr – widersprüchlich`;
  const uncertain = verification?.status === "CONFLICTING_DATA" || verification?.status === "SPECULATIVE" || verification?.status === "MISSING_DATA";
  return `${times[0]} Uhr${uncertain ? " – Termin prüfen" : ""}`;
}

export function displayCandidateDate(candidate: Candidate) {
  return `${displayDate(candidate.event_date)} · ${candidateStartTime(candidate)}`;
}

export function genreMatchLabel(candidate: Candidate) {
  const coverage=candidate.genreCoverage;
  if (!coverage || coverage.total === 0 || coverage.basis === "MISSING") return "Keine Genreangaben";
  return `${coverage.basis === "STANDARD" ? "Standardgenres · " : ""}${coverage.percent} %`;
}
