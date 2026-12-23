import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import "./styles.css";
import {
  addItem as apiAddItem, assignItem as apiAssignItem, createFamily,
  updateItem as apiUpdateItem, updateFamilyName,
  deleteItem as apiDeleteItem, extractPhoto, extractText, getFamily, joinFamily,
  updateMembers,
  listItems, recoverCode, setRecoveryEmail, toggleDoneItem,
  createHomeHandoff, redeemHomeHandoff, rotateInviteCode,
  getAccessToken, setAccessToken,
  googleConnectUrl, syncGoogle, disconnectGoogle, reportGoogleSyncResult,
  getPushPublicKey, subscribePush, unsubscribePush, sendFeedback,
  listMemberPhotos, setMemberPhoto, deleteMemberPhoto,
  listRoutines, addRoutine, updateRoutine, tickRoutine, deleteRoutine,
  type ApiBoardItem, type ApiRoutine, type ExtractionDraft, type GoogleConnectionSummary, type GoogleProposal, type GoogleSource,
} from "./api/client";

type Person = string; // a family member name, or "Everyone"
type Category = "school" | "appointment" | "bill" | "coupon" | "signup" | "event" | "shopping" | "other";
type Screen = "board" | "add" | "confirm" | "item" | "menu" | "settings" | "automatic" | "shopping";

interface BoardItem {
  id: string;
  title: string;
  person: string;
  hosts?: string;
  category: Category;
  date: string; // yyyy-mm-dd, or "" for shopping items (no date)
  time?: string;
  location?: string;
  amount?: string;
  actionNeeded?: string;
  assignedTo?: string;
  done: boolean;
  sourceText?: string;
  source?: string; // gmail|calendar for synced items
  sourceMember?: string; // member name whose account it came from
}

type RoutineKind = "medicine" | "vitamin" | "pregnancy" | "kids" | "habit" | "other";
interface Routine {
  id: string;
  title: string;
  person: string;
  kind: RoutineKind;
  schedule: "daily" | "weekly";
  daysOfWeek: number[]; // ISO 1=Mon … 7=Sun, weekly only
  time?: string; // HH:mm
  reminder: boolean;
  lastDoneDate?: string; // yyyy-mm-dd
  streak: number;
}
const ROUTINE_KINDS: { kind: RoutineKind; label: string; example: string }[] = [
  { kind: "medicine", label: "💊 Medicine", example: "Take medicine" },
  { kind: "vitamin", label: "🌿 Vitamin", example: "Take vitamin" },
  { kind: "pregnancy", label: "🤰 Pregnancy", example: "Prenatal vitamin" },
  { kind: "kids", label: "🧒 Kids", example: "Kids vitamin" },
  { kind: "habit", label: "🏃 Habit", example: "Walk 20 minutes" },
];
const routineKindLabel = (kind: RoutineKind) =>
  ROUTINE_KINDS.find(k => k.kind === kind)?.label ?? "🔁 Routine";
const DAY_LABELS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]; // ISO 1..7
function isoDayOfWeek(dateStr: string): number {
  const day = new Date(dateStr + "T12:00:00").getDay(); // 0=Sun
  return day === 0 ? 7 : day;
}
const routineDueOn = (r: Routine, dateStr: string) =>
  r.schedule === "daily" || r.daysOfWeek.includes(isoDayOfWeek(dateStr));
function previousRoutineDue(r: Routine, dateStr: string): string {
  for (let i = 1; i <= 7; i++) {
    const d = new Date(dateStr + "T12:00:00");
    d.setDate(d.getDate() - i);
    const s = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
    if (routineDueOn(r, s)) return s;
  }
  return "";
}
// Streak still counts while today is pending (last tick was the
// previous scheduled day), but not after a missed scheduled day.
function routineStreak(r: Routine, today: string): number {
  if (!r.lastDoneDate || r.streak <= 0) return 0;
  if (r.lastDoneDate === today) return r.streak;
  return r.lastDoneDate === previousRoutineDue(r, today) ? r.streak : 0;
}
function prettyTime(time?: string): string {
  if (!time) return "";
  const [h, m] = time.split(":").map(Number);
  const suffix = h >= 12 ? "PM" : "AM";
  return `${h % 12 === 0 ? 12 : h % 12}:${String(m).padStart(2, "0")} ${suffix}`;
}

// Web Speech API (Chrome/Edge/Android; iOS Safari support is spotty —
// the mic button explains when it's unavailable).
interface SpeechRecognitionResultLike { 0: { transcript: string }; isFinal: boolean; }
interface SpeechRecognitionEventLike {
  results: ArrayLike<SpeechRecognitionResultLike>;
  resultIndex?: number;
}
interface SpeechRecognitionErrorLike { error?: string; }
interface SpeechRecognitionLike {
  lang: string; interimResults: boolean; continuous: boolean; maxAlternatives: number;
  onresult: ((e: SpeechRecognitionEventLike) => void) | null;
  onerror: ((e: SpeechRecognitionErrorLike) => void) | null;
  onend: (() => void) | null;
  start: () => void; stop: () => void; abort: () => void;
}
type SpeechRecognitionCtor = new () => SpeechRecognitionLike;
// iPad Safari often exposes webkitSpeechRecognition but then fails
// (service-not-allowed / no result), and iPadOS reports as MacIntel
// with touch. Detect it so voice can use single-shot mode and fall
// back to keyboard dictation instead of dead-ending.
function isAppleTouchDevice(): boolean {
  if (typeof navigator === "undefined") return false;
  return /iPad|iPhone|iPod/.test(navigator.userAgent)
    || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
}
function speechRecognitionCtor(): SpeechRecognitionCtor | undefined {
  const w = window as unknown as {
    SpeechRecognition?: SpeechRecognitionCtor;
    webkitSpeechRecognition?: SpeechRecognitionCtor;
  };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition;
}

const FAMILY_PHOTO_KEY = "__family__"; // board photo in the photos map
const photoLabel = (person: string) => person === FAMILY_PHOTO_KEY ? "your family board" : person;
const CATEGORIES: Category[] = ["school", "appointment", "bill", "coupon", "signup", "event", "shopping", "other"];

// Person colors appear only as small avatar dots; everything else
// uses one calm blue/teal accent on white/soft gray.
const PERSON_PALETTE = [
  "#7c6aae", "#4a7fb5", "#b56a8a", "#b57a4a",
  "#5b8a72", "#8a6d3b", "#6a7fb5", "#a85b5b",
];
function personColor(name?: string) {
  if (!name || name === "Everyone") return "#0f766e";
  let hash = 0;
  for (let i = 0; i < name.length; i++) hash = (hash * 31 + name.charCodeAt(i)) >>> 0;
  return PERSON_PALETTE[hash % PERSON_PALETTE.length];
}
function PersonAvatar({ name, small, photo }: {
  name: string; small?: boolean; photo?: string;
}) {
  if (photo) {
    return <img className={small ? "avatar small" : "avatar"} src={photo}
      alt="" aria-hidden="true" />;
  }
  return (
    <span className={small ? "avatar small" : "avatar"} aria-hidden="true"
      style={{ background: personColor(name) }}>{name[0] ?? "?"}</span>
  );
}

// assignedTo is a comma-separated list of member names (one name for
// older items, so they keep working unchanged). "Everyone" is exclusive.
function parseAssignees(value?: string): string[] {
  const names = (value ?? "").split(",").map(n => n.trim()).filter(Boolean);
  if (names.some(n => n.toLowerCase() === "everyone")) return ["Everyone"];
  return [...new Set(names)];
}
function joinAssignees(names: string[]): string {
  const clean = [...new Set(names.map(n => n.trim()).filter(Boolean))];
  if (clean.length === 0 || clean.some(n => n.toLowerCase() === "everyone")) return "Everyone";
  return clean.join(",");
}
function toggleAssignee(current: string | undefined, person: string): string {
  if (person === "Everyone") return "Everyone";
  const names = parseAssignees(current).filter(n => n !== "Everyone");
  return joinAssignees(names.includes(person)
    ? names.filter(n => n !== person) : [...names, person]);
}
const assigneeLabel = (value?: string) => parseAssignees(value).join(", ") || "Everyone";
const isAssignedTo = (item: BoardItem, person: string) =>
  parseAssignees(item.assignedTo).includes(person);

// Checkbox chips: tap members on/off; Everyone clears the rest.
function AssigneeChips({ people, value, onChange, photos, ariaLabel }: {
  people: string[]; value?: string; onChange: (next: string) => void;
  photos: Record<string, string>; ariaLabel: string;
}) {
  const selected = parseAssignees(value);
  return (
    <div className="chips assignee-chips" role="group" aria-label={ariaLabel}>
      {people.map(person => {
        const active = selected.includes(person);
        return (
          <button key={person} type="button" aria-pressed={active}
            className={active ? "chip person-chip active" : "chip person-chip"}
            onClick={() => onChange(toggleAssignee(value, person))}>
            <PersonAvatar name={person} small photo={photos[person]} />
            {active ? "✓ " : ""}{person}
          </button>
        );
      })}
    </div>
  );
}

const VOICE_EXAMPLES = '"Dentist tomorrow 3pm" · "Add milk"';

// Clean inline SVG mic in a colored circle (no emoji).
function MicIcon({ pulsing = false }: { pulsing?: boolean }) {
  return (
    <span className={pulsing ? "mic-icon pulsing" : "mic-icon"} aria-hidden="true">
      <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor"
        strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
        <rect x="9" y="2" width="6" height="12" rx="3" fill="currentColor" stroke="none" />
        <path d="M5 10a7 7 0 0 0 14 0" />
        <path d="M12 19v3" />
      </svg>
    </span>
  );
}

// Chrome/Android fires beforeinstallprompt once the PWA is installable;
// capture it at module load (it can fire before the banner mounts, and
// the banner remounts between start screen and board) so the banner's
// "Add to Home Screen" button can trigger the real one-tap install
// prompt on Android. The button wording is the same on every phone:
// Apple blocks direct install on iOS (and Android without a captured
// prompt can't one-tap either), so there the same button expands the
// manual steps instead.
interface BeforeInstallPromptEvent extends Event {
  prompt: () => Promise<void>;
  userChoice: Promise<{ outcome: "accepted" | "dismissed" }>;
}
let deferredInstallPrompt: BeforeInstallPromptEvent | null = null;
// Set once the user accepts Chrome's prompt (or appinstalled fires), so
// the banner can switch to "Added ✓ … open from your Home Screen icon"
// and stay that way across banner remounts in this browser session.
let appAdded = false;
const INSTALL_AVAILABLE_EVENT = "snapnudge-install-available";
if (typeof window !== "undefined") {
  window.addEventListener("beforeinstallprompt", (e) => {
    e.preventDefault();
    deferredInstallPrompt = e as BeforeInstallPromptEvent;
    window.dispatchEvent(new Event(INSTALL_AVAILABLE_EVENT));
  });
  window.addEventListener("appinstalled", () => {
    deferredInstallPrompt = null;
    appAdded = true;
    window.dispatchEvent(new Event(INSTALL_AVAILABLE_EVENT));
  });
}

// "Add to Home Screen" banner: shown as soon as the app opens (start
// screen and board) and stays until SnapNudge is opened from the Home
// Screen; hidden only then (standalone display mode / iOS
// navigator.standalone). There is no dismiss — in-app browsers can
// report minimal-ui, so that must NOT hide it.
function InstallBanner({ familyId = "" }: { familyId?: string }) {
  const standalone = window.matchMedia("(display-mode: standalone)").matches
    || (window.navigator as { standalone?: boolean }).standalone === true;
  const [canInstall, setCanInstall] = useState(() => deferredInstallPrompt !== null);
  const [added, setAdded] = useState(appAdded);
  const [showSteps, setShowSteps] = useState(false);
  const [installing, setInstalling] = useState(false);
  const [handoffReady, setHandoffReady] = useState(false);
  const [handoffBusy, setHandoffBusy] = useState(false);
  // Logged in? Mint a one-time handoff token and put it in the URL
  // BEFORE Add to Home Screen, so the installed app (separate
  // storage on iOS) opens straight on this board instead of asking
  // for the family code again. Only on tap — the token link is
  // private (works once, expires in 7 days), never share it.
  const prepareHandoff = async () => {
    if (!familyId || handoffReady || handoffBusy) return;
    if (new URLSearchParams(window.location.search).get("handoff")) {
      setHandoffReady(true);
      return;
    }
    setHandoffBusy(true);
    try {
      const { token } = await createHomeHandoff(familyId);
      const url = new URL(window.location.href);
      url.searchParams.set("handoff", token);
      window.history.replaceState(window.history.state, "", url.toString());
      setHandoffReady(true);
    } catch { /* code fallback shown in steps */ }
    finally { setHandoffBusy(false); }
  };
  const toggleSteps = () => {
    if (!showSteps) void prepareHandoff();
    setShowSteps((v) => !v);
  };
  useEffect(() => {
    const sync = () => {
      setCanInstall(deferredInstallPrompt !== null);
      setAdded(appAdded);
    };
    sync();
    window.addEventListener(INSTALL_AVAILABLE_EVENT, sync);
    return () => window.removeEventListener(INSTALL_AVAILABLE_EVENT, sync);
  }, []);
  if (standalone) return null;
  const ua = window.navigator.userAgent;
  const isIOS = /iphone|ipad|ipod/i.test(ua)
    || (/macintosh/i.test(ua) && window.navigator.maxTouchPoints > 1);
  const isAndroid = /android/i.test(ua);
  const install = async () => {
    void prepareHandoff();
    const promptEvent = deferredInstallPrompt;
    if (!promptEvent || installing) return;
    setInstalling(true);
    try {
      await promptEvent.prompt();
      const choice = await promptEvent.userChoice;
      // A captured prompt can only be used once.
      deferredInstallPrompt = null;
      setCanInstall(false);
      if (choice.outcome === "accepted") {
        appAdded = true;
        setAdded(true);
      } else {
        setShowSteps(true); // declined: manual steps
      }
    } catch {
      deferredInstallPrompt = null;
      setCanInstall(false);
      setShowSteps(true);
    } finally {
      setInstalling(false);
    }
  };
  if (added) {
    return (
      <section className="install-banner" aria-label="SnapNudge added to your Home Screen">
        <div className="install-banner-text">
          <strong>Added ✓ Close this browser and open SnapNudge from your Home Screen icon</strong>
        </div>
      </section>
    );
  }
  return (
    <section className="install-banner" aria-label="Add SnapNudge to your Home Screen">
      <div className="install-banner-text">
        <strong>📲 Add SnapNudge to your Home Screen</strong>
        <span>Opens like an app and reminders can reach you.</span>
        {canInstall && !isIOS ? (
          <>
            <button type="button" className="install-banner-action"
              onClick={install} disabled={installing}>
              {installing ? "Adding…"
                : "Add to Home Screen"}
            </button>
            {isAndroid && (
              <span>{"Chrome will ask — tap Install, that's adding to Home Screen"}</span>
            )}
          </>
        ) : (
          <>
            <button type="button" className="install-banner-action"
              aria-expanded={showSteps}
              onClick={toggleSteps}>
              {handoffBusy ? "Preparing your board link…" : showSteps ? "Hide steps" : "Add to Home Screen"}
            </button>
            {showSteps && familyId && (
              <span>{handoffReady
                ? "✓ This page now carries your board — after Add, the Home Screen icon opens it directly, no code again. Don't share this link; it works once."
                : "Preparing your private board link… if the icon ever asks for a code, it's in Menu → Share board."}</span>
            )}
            {showSteps && !familyId && (
              <span>Tip: create or log in to your board first, then add — the icon will open your board directly, no code again.</span>
            )}
            {showSteps && (isIOS ? (
              <ol className="install-banner-steps">
                <li>In Safari, tap <strong>Share</strong> (the box with an arrow).</li>
                <li>Tap <strong>Add to Home Screen</strong>.</li>
                <li>Tap <strong>Add</strong> — SnapNudge is now on your Home Screen.</li>
                <li>Added ✓ Close this browser and open SnapNudge from your Home Screen icon — your board opens directly.</li>
              </ol>
            ) : isAndroid ? (
              <ol className="install-banner-steps">
                <li>In Chrome, tap <strong>⋮</strong> (top right).</li>
                <li>Tap <strong>Install app</strong> or <strong>Add to Home screen</strong>.</li>
                <li>Tap <strong>Install</strong> / <strong>Add</strong> to finish.</li>
                <li>Added ✓ Close this browser and open SnapNudge from your Home Screen icon</li>
              </ol>
            ) : (
              <ol className="install-banner-steps">
                <li>iPhone Safari: <strong>Share → Add to Home Screen → Add</strong>.</li>
                <li>Android Chrome: <strong>⋮ → Install app / Add to Home screen</strong>.</li>
              </ol>
            ))}
          </>
        )}
      </div>
    </section>
  );
}

function HowItWorks() {
  const steps: [string, string][] = [
    ["📸 Snap a notice", "Screenshot a school notice, invite, bill or coupon — AI reads the date for you."],
    ["Say it", `Tap Say it and speak: ${VOICE_EXAMPLES}. Events save too.`],
    ["✉️ Sync Gmail + Calendar", "Each family member connects their own Google account once — it syncs hourly on its own and notifies you, even when the app is closed. Disconnect your own anytime in Settings."],
    ["👨‍👩‍👧‍👦 Shared board", "Everything lands sorted by person, on every family phone. Tap an event's 📍 location to open it in Google Maps."],
    ["🔔 Gentle nudge", "A reminder the day before and 30 minutes before — no nagging."],
    ["🛒 Shopping", "Add what's finished at home, assign who buys, and tick it off when bought."],
    ["🔁 Routines", "Daily/weekly medicine, vitamins, pregnancy care and habits — tick today, keep the streak."],
  ];
  return (
    <div className="how-steps">
      {steps.map(([title, text]) => (
        <div key={title} className="how-step">
          <strong>{title}</strong><span>{text}</span>
        </div>
      ))}
      <p className="tiny-note">Photos are read by AI only to find the date.</p>
    </div>
  );
}

function HelpSuggestionsCard({ onSent }: { onSent: (msg: string) => void }) {
  const [message, setMessage] = useState("");
  const [name, setName] = useState("");
  const [email, setEmail] = useState("");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState("");
  const send = async () => {
    const text = message.trim();
    if (!text) { setError("Write your message first."); return; }
    if (text.length > 2000) { setError("Please keep it under 2,000 characters."); return; }
    const replyTo = email.trim();
    if (replyTo && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(replyTo)) {
      setError("That email doesn't look right — check it or leave it blank.");
      return;
    }
    setSending(true); setError("");
    try {
      await sendFeedback(text, name, replyTo);
      setMessage(""); setName(""); setEmail("");
      onSent("Thanks! Sent ✓");
    } catch {
      setError("Couldn't send just now — please try again in a bit.");
    } finally {
      setSending(false);
    }
  };
  return (
    <details className="collapse-card">
      <summary>💬 Comments or suggestions</summary>
      <p className="note">Need help or have an idea? Write it here and tap Send.</p>
      <div className="form feedback-form">
        <label>Your message
          <textarea value={message} rows={4} maxLength={2000}
            placeholder="What do you need help with, or what should SnapNudge do better?"
            onChange={(e) => setMessage(e.target.value)} disabled={sending} />
        </label>
        <label>Your name (optional)
          <input value={name} maxLength={100} autoComplete="name"
            placeholder="Name" onChange={(e) => setName(e.target.value)} disabled={sending} />
        </label>
        <label>Your email (optional, for a reply)
          <input value={email} type="email" maxLength={254} autoComplete="email"
            placeholder="you@example.com" onChange={(e) => setEmail(e.target.value)} disabled={sending} />
        </label>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="button" className="help-contact-button"
          onClick={() => void send()} disabled={sending || !message.trim()}>
          {sending ? "Sending…" : "Send"}
        </button>
      </div>
    </details>
  );
}

function PrivacyTermsCard({ id }: { id?: string }) {
  return (
    <details className="collapse-card privacy-card" id={id}>
      <summary>🔒 Privacy &amp; Terms</summary>
      <p className="note">Plain language, updated Dec 19, 2026.</p>

      <h3>What SnapNudge stores</h3>
      <p className="note">Your board items, routines, member names and photos, recovery email if you add one, notification subscription if you enable it, and your Google connection if you connect one. Anyone with your family code can see and change the board, so share the code only with your family.</p>

      <h3>Gmail and Calendar</h3>
      <p className="note">Connecting is optional and <strong>read-only</strong>. Google asks only for Gmail, Calendar, or both — whichever you tick. SnapNudge reads recent mail and upcoming calendar events to find dates and reminders, then saves the extracted item to your board. It does not store your mail or calendar events, and it cannot send, edit, or delete them. Disconnect anytime in Settings; you can also remove access in your Google Account.</p>

      <h3>AI reading</h3>
      <p className="note">When you snap a notice, type text, or use voice, that photo or text is sent to Google Gemini to extract the title, date, and details. SnapNudge does not store the source photo. Voice recognition happens in your browser, and only the transcript is sent for extraction. AI can make mistakes, so check important dates.</p>

      <h3>No ads, no selling data</h3>
      <p className="note">SnapNudge does not sell your data and does not show ads. Data is used only to run your board, sync what you connected, and send reminders you asked for.</p>

      <h3>Deleting your data</h3>
      <p className="note">You can delete board items and member or family photos in the app, turn off notifications, and disconnect Google in Settings. Logging out removes the board from that phone but does not delete the family board. To delete the whole board and its data, use <strong>Settings → Comments or suggestions</strong> and tell us the family board name; do not put your family code in the message.</p>

      <h3>Terms</h3>
      <p className="note">SnapNudge is provided free, as-is, while it is being tested. Reminders are best-effort and may be delayed or missed, so do not rely on SnapNudge for emergencies or critical deadlines. You are responsible for what you add and for having permission to share other people’s information. Please do not misuse the service or try to access another family’s board.</p>

      <h3>Contact</h3>
      <p className="note">Questions, help, or a deletion request: after logging in, use <strong>Settings → Comments or suggestions</strong>.</p>
    </details>
  );
}

const STORAGE_KEY = "family-deadline-board-items-v1";
const SYNC_KEY = "family-deadline-board-sync-v1";
const FAMILY_ID_KEY = "family-deadline-board-family-id";
const INVITE_CODE_KEY = "family-deadline-board-invite-code";
const FAMILY_NAME_KEY = "family-deadline-board-family-name";

// Persist the board beyond localStorage: a 1-year cookie backup
// (localStorage can be evicted), so reopening — browser or Home
// Screen — does not ask for the family code again. iOS installed
// apps get separate storage entirely; the one-time handoff token
// in the URL (InstallBanner) covers that first open, then this
// persistence takes over inside the installed app.
const FAMILY_COOKIE = "snapnudge-family";
function persistFamilyCookie(id: string, code: string) {
  try {
    const value = encodeURIComponent(JSON.stringify({
      id, code, accessToken: getAccessToken(),
    }));
    document.cookie = `${FAMILY_COOKIE}=${value}; max-age=${365 * 24 * 60 * 60}; path=/; SameSite=Lax`
      + (window.location.protocol === "https:" ? "; Secure" : "");
  } catch { /* cookie blocked: localStorage still works */ }
}
function clearFamilyCookie() {
  try {
    document.cookie = `${FAMILY_COOKIE}=; max-age=0; path=/; SameSite=Lax`;
  } catch { /* ignore */ }
}
function loadPersistedFamily(): { id: string; code: string; name: string } {
  const id = localStorage.getItem(FAMILY_ID_KEY) ?? "";
  const code = localStorage.getItem(INVITE_CODE_KEY) ?? "";
  const name = localStorage.getItem(FAMILY_NAME_KEY) ?? "";
  if (id || code) return { id, code, name };
  try {
    const match = document.cookie.match(
      new RegExp(`(?:^|; )${FAMILY_COOKIE}=([^;]*)`));
    if (match) {
      const parsed = JSON.parse(decodeURIComponent(match[1])) as
        { id?: string; code?: string; accessToken?: string };
      if (parsed.id || parsed.code) {
        // Restore localStorage from the cookie backup.
        if (parsed.id) localStorage.setItem(FAMILY_ID_KEY, parsed.id);
        if (parsed.code) localStorage.setItem(INVITE_CODE_KEY, parsed.code);
        if (parsed.accessToken) setAccessToken(parsed.accessToken);
        return { id: parsed.id ?? "", code: parsed.code ?? "", name };
      }
    }
  } catch { /* cookie unreadable: start screen */ }
  return { id: "", code: "", name };
}


function iso(offsetDays: number): string {
  const d = new Date();
  d.setDate(d.getDate() + offsetDays);
  // Local date (not UTC) so the weekday the user picked is the date saved.
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}


// Cached items for a family, used only as an offline fallback when the API
// is unreachable. Empty when nothing is cached yet.
function loadCachedItems(familyId: string): BoardItem[] {
  try {
    const raw = localStorage.getItem(`${STORAGE_KEY}:${familyId}`)
      ?? localStorage.getItem(STORAGE_KEY);
    if (raw) return JSON.parse(raw) as BoardItem[];
  } catch { /* fall through to seed */ }
  return [];
}

// Jackson may serialize LocalDate/LocalTime as ISO strings or as arrays
// ([2026,12,18] / [12,15] / [12,15,0]); normalize both to strings.
function normalizeDate(value: string | number[] | null | undefined): string {
  if (Array.isArray(value)) {
    const [y, m, d] = value;
    return `${y}-${String(m).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
  }
  return value ? value.slice(0, 10) : ""; // shopping items have no date
}

function normalizeTime(value: string | number[] | null | undefined): string | undefined {
  if (Array.isArray(value)) {
    const [h, m] = value;
    return `${String(h).padStart(2, "0")}:${String(m ?? 0).padStart(2, "0")}`;
  }
  return value ? value.slice(0, 5) : undefined;
}

function toBoardItem(api: ApiBoardItem): BoardItem {
  return {
    id: api.id,
    title: api.title ?? "",
    person: api.person ?? "Everyone",
    hosts: api.hosts ?? undefined,
    category: (CATEGORIES as string[]).includes(api.category ?? "")
      ? (api.category as Category) : "other",
    date: normalizeDate(api.date),
    time: normalizeTime(api.time),
    location: api.location ?? undefined,
    amount: api.amount ?? undefined,
    actionNeeded: api.actionNeeded ?? undefined,
    assignedTo: api.assignedTo ?? "",
    done: Boolean(api.done),
    sourceText: api.sourceText ?? undefined,
    source: api.source ?? undefined,
    sourceMember: api.sourceMember ?? undefined,
  };
}

function toRoutine(api: ApiRoutine): Routine {
  const kinds: RoutineKind[] = ["medicine", "vitamin", "pregnancy", "kids", "habit", "other"];
  return {
    id: api.id,
    title: api.title ?? "",
    person: api.person ?? "Everyone",
    kind: kinds.includes(api.kind as RoutineKind) ? (api.kind as RoutineKind) : "other",
    schedule: api.schedule === "weekly" ? "weekly" : "daily",
    daysOfWeek: (api.daysOfWeek ?? "").split(",")
      .map(d => parseInt(d.trim(), 10)).filter(d => d >= 1 && d <= 7),
    time: normalizeTime(api.time),
    reminder: api.reminder !== false,
    lastDoneDate: normalizeDate(api.lastDoneDate) || undefined,
    streak: api.streak ?? 0,
  };
}
function loadCachedRoutines(familyId: string): Routine[] {
  try {
    const raw = localStorage.getItem(`snapnudge-routines:${familyId}`);
    if (raw) return JSON.parse(raw) as Routine[];
  } catch { /* fall through */ }
  return [];
}

// Draft times may be free text ("12:15pm"); convert to 24h HH:mm for the
// backend's LocalTime, or omit if unparseable.
function timeForApi(time: string): string | undefined {
  const m = time.trim().match(/^(\d{1,2}):(\d{2})\s*(am|pm)?$/i);
  if (!m) return undefined;
  let h = parseInt(m[1], 10);
  const suffix = m[3]?.toLowerCase();
  if (suffix === "pm" && h < 12) h += 12;
  if (suffix === "am" && h === 12) h = 0;
  if (h > 23) return undefined;
  return `${String(h).padStart(2, "0")}:${m[2]}`;
}

const isUuid = (id: string) =>
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id);

function sectionFor(date: string): "Today" | "This week" | "Later" {
  if (!date) return "Later"; // shopping items are filtered off the board anyway
  const today = iso(0);
  const weekEnd = iso(7);
  if (date <= today) return "Today";
  if (date <= weekEnd) return "This week";
  return "Later";
}

function prettyDate(date: string): string {
  if (!date) return "Shopping list";
  const d = new Date(date + "T12:00:00");
  return d.toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" });
}

// A real calendar date in yyyy-mm-dd form (rejects e.g. 2026-02-30).
function isValidIsoDate(date: string | undefined): boolean {
  if (!date || !/^\d{4}-\d{2}-\d{2}$/.test(date)) return false;
  const [y, m, day] = date.split("-").map(Number);
  const d = new Date(Date.UTC(y, m - 1, day));
  return d.getUTCFullYear() === y && d.getUTCMonth() === m - 1 && d.getUTCDate() === day;
}

// Dedupe key for sync auto-save: same item = same normalized
// title (case/punctuation/spacing-insensitive) on the same date.
function dedupeKey(title: string, date: string): string {
  const normalized = title.toLowerCase().replace(/[^a-z0-9]+/g, " ").trim();
  return `${normalized}|${date}`;
}

// Appointment kind from title/location/category wording, mirroring
// the backend copy (BoardItemService.appointmentKind).
function appointmentKind(text: string): string {
  const all = text.toLowerCase();
  if (/\b(dental|dentist|dds|d\.d\.s|orthodont\w*)\b/.test(all)) return "dental";
  if (/\b(doctor|clinic|medical|checkup|check-up|pediatric\w*|physician|hospital|therapy|therapist)\b/.test(all)) return "medical";
  if (/\b(vision|optometr\w*|eye exam)\b/.test(all)) return "vision";
  if (/\bappointment\b/.test(all)) return "appointment";
  return "";
}

// Same appointment from Calendar + Gmail reminder has different
// titles, so also key on date + time + street number/ZIP, and on
// date + time + person + appointment kind ("Appointment with
// Example Dentist, D.D.S." vs "dental appointment for Member One"
// land once even when only one copy carries the address).
function dedupeKeys(title: string, date: string, time?: string,
                    location?: string, person?: string,
                    category?: string): string[] {
  const keys = [dedupeKey(title, date)];
  if (!time || !date) return keys;
  const street = location?.match(/\b(\d{2,6})\b/)?.[1];
  const zip = location?.match(/\b(\d{5})(?:-\d{4})?\b/)?.[1];
  if (street && zip) {
    keys.push(`place|${date}|${time.slice(0, 5)}|${street}|${zip}`);
  }
  const kind = appointmentKind(`${title} ${location ?? ""} ${category ?? ""}`);
  const who = (person ?? "").trim().toLowerCase();
  if (kind && who && who !== "everyone") {
    keys.push(`appt|${date}|${time.slice(0, 5)}|${who}|${kind}`);
  }
  return keys;
}

// Event location -> Google Maps. A pasted Maps/web link is used as-is;
// a plain venue/address becomes a Maps search (opens the Maps app on
// phones), so tapping the location gives directions-ready results.
function mapsUrl(location: string): string {
  const trimmed = location.trim();
  if (/^https?:\/\//i.test(trimmed)) return trimmed;
  return `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(trimmed)}`;
}

function LocationLink({ location, className }: { location?: string; className?: string }) {
  const trimmed = location?.trim();
  if (!trimmed) return null;
  return (
    <a className={className ? `location-link ${className}` : "location-link"}
      href={mapsUrl(trimmed)} target="_blank" rel="noopener noreferrer"
      aria-label={`Open ${trimmed} in Google Maps`}
      onClick={e => e.stopPropagation()}>
      📍 {trimmed} <span aria-hidden="true">↗</span>
    </a>
  );
}

// Whose account a synced item came from, e.g. "From Member One · Gmail".
// Manual/photo/voice items have no source, so no label.
function sourceLabel(item: { source?: string; sourceMember?: string }): string {
  if (item.source !== "gmail" && item.source !== "calendar") return "";
  const where = item.source === "gmail" ? "Gmail" : "Calendar";
  return item.sourceMember ? `From ${item.sourceMember} · ${where}` : `From ${where}`;
}

interface SyncAddedItem { item: BoardItem; source: GoogleSource; connectionId?: string; memberName?: string; }

// Last completed sync + how many new items it added per source,
// shown in Settings as one short line. Server-stamped (hourly job
// and every phone report in); the local copy is only a fallback
// until the family record loads. A missing source was not synced.
interface SyncSourceResult { added: number; }
interface LastSyncResult {
  at: string; // ISO timestamp
  gmail?: SyncSourceResult;
  calendar?: SyncSourceResult;
}
function loadLastSync(familyId: string): LastSyncResult | null {
  if (!familyId) return null;
  try {
    const raw = localStorage.getItem(`snapnudge-last-sync:${familyId}`);
    return raw ? JSON.parse(raw) as LastSyncResult : null;
  } catch { return null; }
}
// The server's stamp wins over this phone's local copy when newer:
// the hourly job and other phones sync too.
function serverLastSync(fam: {
  googleLastSyncAtMillis?: number | null;
  googleLastGmailAdded?: number | null;
  googleLastCalendarAdded?: number | null;
}): LastSyncResult | null {
  if (!fam.googleLastSyncAtMillis) return null;
  return {
    at: new Date(fam.googleLastSyncAtMillis).toISOString(),
    ...(fam.googleLastGmailAdded != null
      ? { gmail: { added: fam.googleLastGmailAdded } } : {}),
    ...(fam.googleLastCalendarAdded != null
      ? { calendar: { added: fam.googleLastCalendarAdded } } : {}),
  };
}

interface Draft {
  title: string; person: Person; hosts: string; category: Category; date: string; time: string;
  location: string; amount: string; actionNeeded: string; assignedTo: Person | "";
  sourceText: string; imageUrl?: string;
  source?: string; sourceMember?: string; // Google proposal origin, if any
  confidence?: number; // AI extraction confidence 0-1, when AI read it
  aiRead?: boolean; // true when fields came from AI extraction
}

const emptyDraft = (): Draft => ({
  title: "", person: "Everyone", hosts: "", category: "school", date: iso(1), time: "",
  location: "", amount: "", actionNeeded: "", assignedTo: "Everyone", sourceText: "",
});

// Keyword-heuristic fallback, used only when AI extraction is unavailable.
// The confirm screen is where a parent verifies either way.
function draftFromText(text: string, people: Person[]): Draft {
  const lower = text.toLowerCase();
  const person: Person = people.find(p => p !== "Everyone" && lower.includes(p.toLowerCase())) ?? "Everyone";
  const category: Category =
    /bill|pay|due \$/.test(lower) ? "bill" :
    /coupon|% off|expires/.test(lower) ? "coupon" :
    /appointment|doctor|dentist|ortho/.test(lower) ? "appointment" :
    /sign.?up|register/.test(lower) ? "signup" :
    /invite|invitation|party|bhajan|birthday|wedding|celebration|join us/.test(lower) ? "event" :
    /grocer|shopping|ran out|buy |milk|rice|eggs|bread/.test(lower) ? "shopping" : "school";
  const timeMatch = text.match(/(\d{1,2}:\d{2}\s*(?:am|pm)?)/i);
  const amountMatch = text.match(/\$[\d,]+(?:\.\d{2})?/);
  // Invite fallback keeps the names: quoted headline is the title,
  // "Invited by …" is hosts (not the person), and a member named in
  // the title is who the event is for.
  const quoted = text.match(/[“"]([^”"]{3,90})[”"]/)?.[1]?.trim() ?? "";
  const firstLine = text.trim().split("\n")[0]?.slice(0, 80) ?? "";
  const title = quoted || firstLine;
  const hosts = text.match(
    /(?:invited by|hosted by|organized by|presented by|hosts?)\s*[:\-]?\s*([^\n|.;]+)/i,
  )?.[1]?.trim().replace(/[,.;:]+$/, "") ?? "";
  const titlePerson = people.find(p => p !== "Everyone"
    && title.toLowerCase().includes(p.toLowerCase()));
  return {
    ...emptyDraft(), title, person: titlePerson ?? person, hosts, category,
    date: category === "shopping" ? "" : iso(1),
    time: timeMatch ? timeMatch[1] : "", amount: amountMatch ? amountMatch[0] : "",
    sourceText: text.trim(),
  };
}

// Map an AI extraction result onto the confirm-screen draft, validating
// person/category/date/time so a bad model answer can't break the form.
function draftFromExtraction(result: ExtractionDraft, people: Person[], imageUrl?: string): Draft {
  const person = people.includes(result.person)
    ? (result.person as Person) : "Everyone";
  const category = (CATEGORIES as string[]).includes(result.category)
    ? (result.category as Category) : "other";
  const date = /^\d{4}-\d{2}-\d{2}$/.test(result.date)
    ? result.date : category === "shopping" ? "" : iso(1);
  const time = /^\d{1,2}:\d{2}$/.test(result.time) ? result.time : "";
  return {
    ...emptyDraft(),
    title: result.title ?? "", person, hosts: result.hosts ?? "",
    category, date, time,
    location: result.location ?? "", amount: result.amount ?? "",
    actionNeeded: result.actionNeeded ?? "",
    // A named person's event assigns to them; Everyone stays Everyone.
    assignedTo: person,
    sourceText: result.sourceText ?? "",
    imageUrl,
    confidence: typeof result.confidence === "number" ? result.confidence : undefined,
    aiRead: true,
  };
}


// Auto-save rule: title + date at >=0.5 confidence, or a clear event
// (exact name + date + time/place/hosts) even if the model hedged to
// 0.35 — uploading an invite should just add it, with Undo.
const GENERIC_TITLES = new Set(["", "event", "events", "invitation",
  "invite", "party", "bhajan", "celebration", "gathering", "function",
  "program", "reminder", "notice", "join us", "save the date"]);
function shouldAutoSave(result: ExtractionDraft, extracted: Draft): boolean {
  const title = extracted.title.trim();
  if (!title || GENERIC_TITLES.has(title.toLowerCase())) return false;
  if (extracted.category !== "shopping"
      && !/^\d{4}-\d{2}-\d{2}$/.test(result.date)) return false;
  const confidence = result.confidence ?? 0;
  if (confidence >= 0.5) return true;
  return confidence >= 0.35 && extracted.category === "event"
    && Boolean(extracted.time || extracted.location || extracted.hosts);
}

// Read a photo file, downscaling to max 1600px JPEG via canvas so uploads
// stay small/fast. Falls back to the original file if canvas decoding
// fails (e.g. unusual formats).
async function readPhotoForExtraction(
  file: File,
): Promise<{ base64: string; mimeType: string; imageUrl: string }> {
  const originalUrl = URL.createObjectURL(file);
  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const el = new Image();
      el.onload = () => resolve(el);
      el.onerror = reject;
      el.src = originalUrl;
    });
    const scale = Math.min(1, 1600 / Math.max(img.naturalWidth, img.naturalHeight));
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("no canvas context");
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    const dataUrl = canvas.toDataURL("image/jpeg", 0.85);
    return { base64: dataUrl.split(",")[1] ?? "", mimeType: "image/jpeg", imageUrl: dataUrl };
  } catch {
    const dataUrl = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result));
      reader.onerror = reject;
      reader.readAsDataURL(file);
    });
    return {
      base64: dataUrl.split(",")[1] ?? "",
      mimeType: file.type || "image/jpeg",
      imageUrl: originalUrl,
    };
  }
}

// Member avatar crop: drag to position + zoom, circular preview.
interface PhotoCrop { person: Person; url: string; width: number; height: number; zoom: number; x: number; y: number; }
function cropPhotoToDataUrl(crop: PhotoCrop): Promise<string> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => {
      const size = 240; // preview px
      const scale = Math.max(size / crop.width, size / crop.height) * crop.zoom;
      const canvas = document.createElement("canvas");
      canvas.width = 200; canvas.height = 200;
      const ctx = canvas.getContext("2d");
      if (!ctx) { reject(new Error("no canvas")); return; }
      // preview offset -> source rect
      const srcSize = size / scale;
      const srcX = (crop.width - srcSize) / 2 - crop.x / scale;
      const srcY = (crop.height - srcSize) / 2 - crop.y / scale;
      ctx.drawImage(img, srcX, srcY, srcSize, srcSize, 0, 0, 200, 200);
      resolve(canvas.toDataURL("image/jpeg", 0.82));
    };
    img.onerror = reject;
    img.src = crop.url;
  });
}
function clampCrop(c: PhotoCrop): PhotoCrop {
  const size = 240;
  const scale = Math.max(size / c.width, size / c.height) * c.zoom;
  const maxX = Math.max(0, (c.width * scale - size) / 2);
  const maxY = Math.max(0, (c.height * scale - size) / 2);
  return { ...c, x: Math.min(maxX, Math.max(-maxX, c.x)), y: Math.min(maxY, Math.max(-maxY, c.y)) };
}

export default function App() {
  const [screen, setScreenState] = useState<Screen>("board");
  const screenRef = useRef<Screen>("board");
  const navDepthRef = useRef(0);

  // In-app back navigation: every screen change pushes a history entry,
  // so Android's system back button and iPhone's swipe-back return to
  // the previous SnapNudge screen instead of closing the app. Only at
  // the Board (depth 0) does back leave the app. Bottom-nav active
  // state follows `screen`, so it stays in sync on back/forward too.
  function showScreen(next: Screen) {
    screenRef.current = next;
    setScreenState(next);
  }
  // Forward navigation (bottom nav, pills, item tap, confirm, …).
  function setScreen(next: Screen) {
    if (next === screenRef.current) return;
    navDepthRef.current += 1;
    window.history.pushState(
      { snapScreen: next, snapDepth: navDepthRef.current }, "");
    showScreen(next);
    window.scrollTo(0, 0);
  }
  // Finishing a flow (saved, discarded, deleted, log in/out) replaces
  // the current entry instead of stacking, so back doesn't return to a
  // completed form.
  function replaceScreen(next: Screen) {
    window.history.replaceState(
      { snapScreen: next, snapDepth: navDepthRef.current }, "");
    showScreen(next);
    window.scrollTo(0, 0);
  }
  // "← Board" links unwind the whole in-app stack to the Board entry.
  function goBoard() {
    if (screenRef.current === "board") return;
    if (navDepthRef.current > 0) window.history.go(-navDepthRef.current);
    else replaceScreen("board");
  }
  useEffect(() => {
    // Seed the entry the app loaded on as the Board (depth 0), keeping
    // any query string (e.g. ?google=connected) for the effect below.
    if (!window.history.state?.snapScreen) {
      window.history.replaceState(
        { snapScreen: screenRef.current, snapDepth: 0 }, "",
        window.location.pathname + window.location.search);
    } else {
      navDepthRef.current = window.history.state.snapDepth ?? 0;
      showScreen(window.history.state.snapScreen);
    }
    const onPopState = (e: PopStateEvent) => {
      const state = e.state as { snapScreen?: Screen; snapDepth?: number } | null;
      navDepthRef.current = state?.snapDepth ?? 0;
      showScreen(state?.snapScreen ?? "board");
    };
    window.addEventListener("popstate", onPopState);
    return () => window.removeEventListener("popstate", onPopState);
  }, []);
  const [persistedFamily] = useState(loadPersistedFamily);
  const [familyId, setFamilyId] = useState<string>(persistedFamily.id);
  const [inviteCode, setInviteCode] = useState<string>(persistedFamily.code);
  const [familyName, setFamilyName] = useState<string>(persistedFamily.name);
  const [items, setItems] = useState<BoardItem[]>(() =>
    familyId ? loadCachedItems(familyId) : []);
  // null = first load in flight, true = synced with backend, false = offline fallback
  const [online, setOnline] = useState<boolean | null>(null);
  const [syncing, setSyncing] = useState(false);
  // Consecutive failed syncs. The free backend sleeps and can take
  // ~30-60s to wake (or briefly 502 while redeploying), so the first few
  // failures read as "reconnecting", not "offline".
  const [syncFailures, setSyncFailures] = useState(0);
  const refreshInFlight = useRef(false);
  const [members, setMembers] = useState<string[]>(() => {
    try {
      const parsed = familyId
        ? JSON.parse(localStorage.getItem(`snapnudge-members:${familyId}`) ?? "[]")
        : [];
      return Array.isArray(parsed) ? parsed.filter(m => typeof m === "string") : [];
    } catch { return []; }
  });
  // Member order comes from the backend; the frontend does not reorder it.
  const PEOPLE: Person[] = [...members, "Everyone"];
  const [startTab, setStartTab] = useState<"create" | "login">("create");
  const [startName, setStartName] = useState("");
  const [startMembers, setStartMembers] = useState<string[]>(["", ""]);
  const [memberEdits, setMemberEdits] = useState<{ original: string; name: string }[]>([]);
  const [membersBusy, setMembersBusy] = useState(false);
  const [membersError, setMembersError] = useState("");
  const [startCode, setStartCode] = useState(persistedFamily.code);
  const [startEmail, setStartEmail] = useState("");
  const [recoverEmail, setRecoverEmail] = useState("");
  const [recoverBusy, setRecoverBusy] = useState(false);
  const [recoverMessage, setRecoverMessage] = useState("");
  const [familyRecoveryEmail, setFamilyRecoveryEmail] = useState("");
  const [recoverySaveBusy, setRecoverySaveBusy] = useState(false);
  const [recoverySaveError, setRecoverySaveError] = useState("");
  const [startBusy, setStartBusy] = useState(false);
  const [startError, setStartError] = useState("");
  const [filter, setFilter] = useState<Person | "All">("All");
  const [toBuyOpen, setToBuyOpen] = useState(false); // collapsed by default
  const [routines, setRoutines] = useState<Routine[]>(() =>
    familyId ? loadCachedRoutines(familyId) : []);
  const [routinesOpen, setRoutinesOpen] = useState(false);
  const [routineBusy, setRoutineBusy] = useState(false);
  const [routineTitle, setRoutineTitle] = useState("");
  const [routinePerson, setRoutinePerson] = useState<string>("Everyone");
  const [routineKind, setRoutineKind] = useState<RoutineKind>("medicine");
  const [routineSchedule, setRoutineSchedule] = useState<"daily" | "weekly">("daily");
  const [routineDays, setRoutineDays] = useState<number[]>([1, 3, 5]);
  const [routineTime, setRoutineTime] = useState("08:00");
  const [routineReminder, setRoutineReminder] = useState(true);
  const [editingRoutineId, setEditingRoutineId] = useState("");
  const [editingItemId, setEditingItemId] = useState("");
  const [itemEdit, setItemEdit] = useState<Draft>(emptyDraft());
  const [itemEditBusy, setItemEditBusy] = useState(false);
  const [itemEditError, setItemEditError] = useState("");
  const [editingProposalIndex, setEditingProposalIndex] = useState(-1);
  const [familyNameEdit, setFamilyNameEdit] = useState("");
  const [familyNameBusy, setFamilyNameBusy] = useState(false);
  const [selectedId, setSelectedId] = useState<string>("");
  const [draft, setDraft] = useState<Draft>(emptyDraft());
  const [extracting, setExtracting] = useState(false);
  const [extractNote, setExtractNote] = useState("");
  // Unsure photos from a multi-upload wait here and are confirmed
  // one by one; confident ones auto-save during the batch.
  const [confirmQueue, setConfirmQueue] = useState<Array<{ draft: Draft; note: string }>>([]);
  const [photoProgress, setPhotoProgress] = useState<{ done: number; total: number } | null>(null);
  const [pasteText, setPasteText] = useState("");
  const [toast, setToast] = useState("");
  const [undoItemIds, setUndoItemIds] = useState<string[]>([]);
  const [undoDoneItem, setUndoDoneItem] = useState<BoardItem | null>(null);
  const [googleConnected, setGoogleConnected] = useState<boolean>(() => {
    try { return Boolean(JSON.parse(localStorage.getItem(SYNC_KEY) ?? "{}").google); } catch { return false; }
  });
  // Gmail / Calendar choice: both on by default, remembered across the
  // Google consent redirect and later visits.
  const [syncGmail, setSyncGmail] = useState<boolean>(() => {
    try { return JSON.parse(localStorage.getItem(SYNC_KEY) ?? "{}").gmail !== false; } catch { return true; }
  });
  const [syncCalendar, setSyncCalendar] = useState<boolean>(() => {
    try { return JSON.parse(localStorage.getItem(SYNC_KEY) ?? "{}").calendar !== false; } catch { return true; }
  });
  const googleSources: GoogleSource[] = [
    ...(syncGmail ? ["gmail" as const] : []),
    ...(syncCalendar ? ["calendar" as const] : []),
  ];
  const googleSourcesLabel = syncGmail && syncCalendar
    ? "Gmail & Calendar" : syncGmail ? "Gmail" : syncCalendar ? "Calendar" : "";
  // Sources Google actually granted (server-reported), kept separate
  // from the tick boxes above: ticking Gmail in Settings does not mean
  // Gmail is connected yet. Home uses this to offer connecting the
  // missing source when only one of Gmail/Calendar is connected.
  // Older saved state has no connectedSources; infer it from the
  // gmail/calendar flags saved alongside google:true.
  const [connectedSources, setConnectedSources] = useState<GoogleSource[]>(() => {
    try {
      const saved = JSON.parse(localStorage.getItem(SYNC_KEY) ?? "{}");
      if (!saved.google) return [];
      if (Array.isArray(saved.connectedSources)) {
        return saved.connectedSources.filter(
          (x: unknown): x is GoogleSource => x === "gmail" || x === "calendar");
      }
      return [
        ...(saved.gmail !== false ? ["gmail" as const] : []),
        ...(saved.calendar !== false ? ["calendar" as const] : []),
      ];
    } catch { return []; }
  });
  const connectedLabel = connectedSources.includes("gmail") && connectedSources.includes("calendar")
    ? "Gmail & Calendar"
    : connectedSources.includes("gmail") ? "Gmail"
    : connectedSources.includes("calendar") ? "Calendar" : "";
  const [proposals, setProposals] = useState<GoogleProposal[]>([]);
  const [syncAdded, setSyncAdded] = useState<SyncAddedItem[]>([]);
  const [syncSkippedDuplicates, setSyncSkippedDuplicates] = useState(0);
  const [googleSyncing, setGoogleSyncing] = useState(false);
  const [googleSyncError, setGoogleSyncError] = useState("");
  const [googleSyncedOnce, setGoogleSyncedOnce] = useState(false);
  const [lastSync, setLastSync] = useState<LastSyncResult | null>(
    () => loadLastSync(localStorage.getItem(FAMILY_ID_KEY) ?? ""));
  const [googleDisconnectBusy, setGoogleDisconnectBusy] = useState(false);
  // Pre-connect sheet: Google's unverified-app warning has no
  // Continue button, only an underlined "(unsafe)" link, so explain
  // that tap before redirecting to Google.
  const [showGoogleWarningHelp, setShowGoogleWarningHelp] = useState(false);
  const [googleConnectBusy, setGoogleConnectBusy] = useState(false);
  // Per-member Google connections (server-reported). Each member
  // connects their own account; connectMember picks whose turn it is.
  const [googleConnections, setGoogleConnections] =
    useState<GoogleConnectionSummary[]>([]);
  // Only each member connects their own Gmail/Calendar, from their
  // own phone. This phone remembers who it belongs to; once that
  // member is connected here, there is no picker for anyone else.
  const [myMember, setMyMemberState] = useState(
    () => localStorage.getItem("snapnudge-my-member") ?? "");
  const setMyMember = (name: string) => {
    setMyMemberState(name);
    localStorage.setItem("snapnudge-my-member", name);
  };
  // Never infer this phone's owner from an existing connection or
  // from the first member: a new phone must say who it belongs to
  // before it can connect, reconnect, or disconnect anyone.
  const connectMemberName = myMember && members.includes(myMember)
    ? myMember
    : "";
  const connectMemberConnection = googleConnections.find(
    c => c.memberName === connectMemberName);
  const unconnectedMembers = members.filter(
    m => !googleConnections.some(c => c.memberName === m));
  const googleSyncInFlight = useRef(false);
  // Family id auto-sync already tried for this app open (once per open;
  // the 30-minute throttle below is what persists across opens).
  const autoSyncAttemptedFor = useRef("");
  const [pushEnabled, setPushEnabled] = useState(false);
  const [pushBusy, setPushBusy] = useState(false);
  const [pushMessage, setPushMessage] = useState("");
  const [memberPhotos, setMemberPhotos] = useState<Record<string, string>>(() => {
    try {
      return familyId
        ? JSON.parse(localStorage.getItem(`snapnudge-photos:${familyId}`) ?? "{}")
        : {};
    } catch { return {}; }
  });
  const [photoBusy, setPhotoBusy] = useState("");
  const [photoCrop, setPhotoCrop] = useState<PhotoCrop | null>(null);
  const cropDragRef = useRef<{ px: number; py: number; x: number; y: number } | null>(null);
  // Locally changed photos (person -> timestamp) win over a GET photos
  // response that started before the change, so a refresh racing the
  // upload can't wipe a just-added photo off the screen.
  const photoChangedAtRef = useRef<Record<string, number>>({});
  const photoTargetRef = useRef<Person>("Everyone");
  const photoFileRef = useRef<HTMLInputElement>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  const shopFileRef = useRef<HTMLInputElement>(null);
  const [shopName, setShopName] = useState("");
  const [shopQty, setShopQty] = useState("");
  const [shopBuyer, setShopBuyer] = useState<string>("Everyone");
  const [checkDays, setCheckDays] = useState<number[]>([6]); // Saturday default, multi-select
  const [checkTime, setCheckTime] = useState("10:00");
  const [checkOpen, setCheckOpen] = useState(false);
  const [boughtOpen, setBoughtOpen] = useState(false);
  const [clearingBought, setClearingBought] = useState(false);
  const [expandedShopId, setExpandedShopId] = useState<string>("");
  const [tickingIds, setTickingIds] = useState<string[]>([]);
  // No shopping checkbox: the green tick beside delete marks bought.
  const [listening, setListening] = useState(false);
  const [voiceStopping, setVoiceStopping] = useState(false);
  const [voiceTranscript, setVoiceTranscript] = useState("");
  const [voiceNote, setVoiceNote] = useState("");
  // Keyboard-dictation fallback (iPad/iPhone Safari): tap the field,
  // tap the keyboard microphone, dictate, then Add.
  const [voiceFallbackOpen, setVoiceFallbackOpen] = useState(false);
  const [voiceFallbackText, setVoiceFallbackText] = useState("");
  const voiceTimeoutRef = useRef<number | null>(null);
  const recognitionRef = useRef<SpeechRecognitionLike | null>(null);
  const finalTranscriptRef = useRef("");
  const interimTranscriptRef = useRef("");

  // Don't leave the microphone running if the app unmounts.
  useEffect(() => () => {
    if (voiceTimeoutRef.current !== null) window.clearTimeout(voiceTimeoutRef.current);
    recognitionRef.current?.abort();
    recognitionRef.current = null;
  }, []);

  // Server-reported Google state: per-member connections win over
  // the old single-connection flags (aggregate kept for older
  // backends / first paint from cache).
  function applyGoogleState(fam: {
    googleConnected?: boolean;
    googleConnectedSources?: GoogleSource[] | null;
    googleConnections?: GoogleConnectionSummary[] | null;
    googleLastSyncAtMillis?: number | null;
    googleLastGmailAdded?: number | null;
    googleLastCalendarAdded?: number | null;
  }) {
    if (Array.isArray(fam.googleConnections)) {
      setGoogleConnections(fam.googleConnections);
      setGoogleConnected(fam.googleConnections.length > 0);
      const sources = [...new Set(
        fam.googleConnections.flatMap(c => c.sources ?? []))];
      setConnectedSources(sources);
    } else if (typeof fam.googleConnected === "boolean") {
      setGoogleConnected(fam.googleConnected);
      if (!fam.googleConnected) {
        setConnectedSources([]);
        setGoogleConnections([]);
      } else if (fam.googleConnectedSources?.length) {
        setConnectedSources(fam.googleConnectedSources);
      }
    }
    const serverSync = serverLastSync(fam);
    if (serverSync) setLastSync(prev =>
      !prev || serverSync.at >= prev.at ? serverSync : prev);
  }

  // Returning from Google consent:
  // /?google=connected|error&familyId=<uuid>
  // The callback carries familyId because consent may have started on
  // family-deadline-board.vercel.app while this redirect lands on
  // snapnudge.vercel.app — a different origin whose localStorage has
  // no saved family, which used to dump the user on Create board.
  // Adopt that family immediately (Board home, not the start screen),
  // then fill in name/code/members from the API.
  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const google = params.get("google");
    if (!google) return;
    const returnedFamilyId = params.get("familyId") ?? "";
    const returnedHandoff = params.get("handoff") ?? "";
    navDepthRef.current = 0;
    window.history.replaceState({ snapScreen: "board", snapDepth: 0 }, "", window.location.pathname);
    const savedFamilyId = localStorage.getItem(FAMILY_ID_KEY) ?? "";
    const fid = isUuid(returnedFamilyId) ? returnedFamilyId : savedFamilyId;
    if (returnedHandoff
        && (fid !== savedFamilyId || !getAccessToken())) {
      void redeemHomeHandoff(returnedHandoff).then(fam => {
        adoptFamily(fam.id, fam.inviteCode ?? "", fam.name ?? "",
          fam.members ?? [], google === "connected");
        applyGoogleState(fam);
      }).catch(() => { /* refresh/login fallback below */ });
    } else if (fid && fid !== savedFamilyId) {
      let cachedMembers: string[] = [];
      try {
        const parsed = JSON.parse(
          localStorage.getItem(`snapnudge-members:${fid}`) ?? "[]");
        if (Array.isArray(parsed)) {
          cachedMembers = parsed.filter(m => typeof m === "string");
        }
      } catch { /* cache is best-effort */ }
      adoptFamily(fid, "", "", cachedMembers, google === "connected");
      void getFamily(fid).then(fam => {
        // Ignore a late answer if the user already switched boards.
        if ((localStorage.getItem(FAMILY_ID_KEY) ?? "") !== fid) return;
        if (fam.inviteCode) {
          localStorage.setItem(INVITE_CODE_KEY, fam.inviteCode);
          setInviteCode(fam.inviteCode);
        }
        if (fam.name) {
          localStorage.setItem(FAMILY_NAME_KEY, fam.name);
          setFamilyName(fam.name);
        }
        if (Array.isArray(fam.members)) {
          setMembers(fam.members);
          try {
            localStorage.setItem(
              `snapnudge-members:${fid}`, JSON.stringify(fam.members));
          } catch { /* cache is best-effort */ }
        }
        applyGoogleState(fam);
      }).catch(() => { /* board still loads by familyId; refresh retries */ });
    }
    if (google === "connected") {
      setGoogleConnected(true);
      showScreen("board");
      // One-time connect: back to the board, auto-sync runs on its own
      // (clear the throttle so this first sync isn't skipped).
      if (fid) localStorage.removeItem(`snapnudge-google-autosync:${fid}`);
      setToast("Google connected ✓ — syncing automatically");
    } else if (fid) {
      setScreen("automatic");
      setGoogleSyncError("Google connect didn't finish. Try Connect again.");
    } else {
      setGoogleSyncError("Google connect didn't finish. Try Connect again.");
      setToast("Google connect didn't finish. Try Connect again.");
    }
    // adoptFamily/showScreen are stable enough for this one-shot
    // return-from-consent handling.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Home Screen first open: redeem the one-time handoff token the
  // browser put in the URL before Add to Home Screen, landing
  // straight on the board — no family code asked again. When this
  // browser is already logged in, leave the token untouched in the
  // URL so Add to Home Screen still captures it. Fallback: a saved
  // family code with no family id auto-joins.
  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const handoff = params.get("handoff");
    if (handoff && (!familyId || !getAccessToken())) {
      void redeemHomeHandoff(handoff).then(fam => {
        window.history.replaceState(
          { snapScreen: "board", snapDepth: 0 }, "", window.location.pathname);
        adoptFamily(fam.id, fam.inviteCode ?? "", fam.name ?? "",
          fam.members ?? [], Boolean(fam.googleConnected));
        applyGoogleState(fam);
        setToast("Welcome back ✓ — your board, no code needed");
      }).catch(() => {
        window.history.replaceState(
          { snapScreen: "board", snapDepth: 0 }, "", window.location.pathname);
        setToast("That link expired — log in with your family code");
      });
    } else if (inviteCode && (!familyId || !getAccessToken())) {
      // Existing devices from before access tokens: the saved family
      // code establishes a token once, with no extra login prompt.
      void joinFamily(inviteCode).then(fam => {
        adoptFamily(fam.id, fam.inviteCode ?? inviteCode, fam.name ?? "",
          fam.members ?? [], Boolean(fam.googleConnected));
        applyGoogleState(fam);
      }).catch(() => { /* start screen; code prefilled below */ });
    }
    // One-shot on first open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Cache items per family for the offline fallback.
  useEffect(() => {
    if (familyId) localStorage.setItem(`${STORAGE_KEY}:${familyId}`, JSON.stringify(items));
  }, [items, familyId]);
  useEffect(() => {
    if (familyId) {
      try {
        localStorage.setItem(`snapnudge-routines:${familyId}`, JSON.stringify(routines));
      } catch { /* cache is best-effort */ }
    }
  }, [routines, familyId]);

  const refreshItems = useCallback(async (fid: string, quiet = false) => {
    if (refreshInFlight.current) return;
    refreshInFlight.current = true;
    if (!quiet) setSyncing(true);
    void getFamily(fid).then(fam => {
      applyGoogleState(fam);
      if (Array.isArray(fam.members)) {
        setMembers(fam.members);
        try {
          localStorage.setItem(`snapnudge-members:${fid}`, JSON.stringify(fam.members));
        } catch { /* cache is best-effort */ }
      }
    }).catch(() => { /* keep cached members */ });
    const photosRequestedAt = Date.now();
    void listMemberPhotos(fid).then(photos => {
      setMemberPhotos(prev => {
        const merged = { ...photos };
        for (const [person, at] of Object.entries(photoChangedAtRef.current)) {
          if (at > photosRequestedAt) {
            if (prev[person]) merged[person] = prev[person];
            else delete merged[person];
          }
        }
        try {
          localStorage.setItem(`snapnudge-photos:${fid}`, JSON.stringify(merged));
        } catch { /* cache is best-effort */ }
        return merged;
      });
    }).catch(() => { /* keep cached photos */ });
    void listRoutines(fid).then(list => {
      setRoutines(list.map(toRoutine));
    }).catch(() => { /* keep cached routines; older backend has none */ });
    try {
      const apiItems = await listItems(fid);
      setItems(apiItems.map(toBoardItem));
      setOnline(true);
      setSyncFailures(0);
    } catch {
      // API unreachable yet (backend waking/redeploying, or truly offline):
      // keep showing cached items; the retry effect below tries again on
      // its own, so nobody has to tap Refresh.
      setOnline(false);
      setSyncFailures(n => n + 1);
      setItems(prev => (prev.length > 0 ? prev : loadCachedItems(fid)));
    } finally {
      refreshInFlight.current = false;
      if (!quiet) setSyncing(false);
    }
  }, []);

  // Initial load + cross-phone sync: refresh on focus and every 30s.
  useEffect(() => {
    if (!familyId) return;
    void refreshItems(familyId);
    const onFocus = () => void refreshItems(familyId, true);
    window.addEventListener("focus", onFocus);
    const interval = setInterval(onFocus, 30_000);
    return () => { window.removeEventListener("focus", onFocus); clearInterval(interval); };
  }, [familyId, refreshItems]);

  // After a failed sync, retry automatically with backoff (5s, 10s, 20s,
  // then every 30s) until the board answers.
  useEffect(() => {
    if (!familyId || online !== false) return;
    const delay = Math.min(5_000 * 2 ** Math.max(0, syncFailures - 1), 30_000);
    const timer = setTimeout(() => void refreshItems(familyId, true), delay);
    return () => clearTimeout(timer);
  }, [familyId, online, syncFailures, refreshItems]);

  function adoptFamily(
    id: string, code: string, name: string, familyMembers: string[] = [],
    googleConnectedAfter = false,
  ) {
    localStorage.setItem(FAMILY_ID_KEY, id);
    if (code) localStorage.setItem(INVITE_CODE_KEY, code);
    localStorage.setItem(FAMILY_NAME_KEY, name);
    persistFamilyCookie(id, code || localStorage.getItem(INVITE_CODE_KEY) || "");
    try {
      localStorage.setItem(`snapnudge-members:${id}`, JSON.stringify(familyMembers));
    } catch { /* cache is best-effort */ }
    setInviteCode(code); setFamilyName(name); setOnline(null);
    setItems(loadCachedItems(id));
    setRoutines(loadCachedRoutines(id)); setRoutinesOpen(false);
    setMembers(familyMembers); setFilter("All");
    setGoogleConnected(googleConnectedAfter); setConnectedSources([]); setGoogleConnections([]); 
    setProposals([]); setSyncAdded([]); setLastSync(loadLastSync(id));
    try {
      setMemberPhotos(JSON.parse(
        localStorage.getItem(`snapnudge-photos:${id}`) ?? "{}"));
    } catch { setMemberPhotos({}); }
    setFamilyId(id); replaceScreen("board");
  }

  async function handleCreateFamily() {
    const name = startName.trim() || "Our family";
    const email = startEmail.trim();
    const newMembers = [...new Set(startMembers.map(m => m.trim()).filter(Boolean))];
    if (newMembers.length === 0) {
      setStartError("Add at least one family member — who is this board for?");
      return;
    }
    if (newMembers.some(m => m.toLowerCase() === "everyone")) {
      setStartError('"Everyone" is reserved for whole-family items — use a real name.');
      return;
    }
    if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      setStartError("That recovery email doesn't look right — check it or leave it blank.");
      return;
    }
    setStartBusy(true); setStartError("");
    try {
      const fam = await createFamily(name, email || undefined, newMembers);
      adoptFamily(fam.id, fam.inviteCode ?? "", fam.name ?? name, fam.members ?? newMembers);
      setToast(`Board created — invite code ${fam.inviteCode}`);
    } catch {
      setStartError("Couldn't reach the board service. It may be waking up — try again in a minute.");
    } finally { setStartBusy(false); }
  }

  async function handleJoinFamily() {
    if (!startCode.trim()) { setStartError("Enter your family code."); return; }
    setStartBusy(true); setStartError("");
    try {
      const fam = await joinFamily(startCode);
      adoptFamily(fam.id, fam.inviteCode ?? "", fam.name ?? "", fam.members ?? []);
      setToast("Joined the family board ✓");
    } catch {
      setStartError("That code didn't work, or the service is waking up. Check the code and try again.");
    } finally { setStartBusy(false); }
  }

  async function handleRecoverCode() {
    const email = recoverEmail.trim();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      setRecoverMessage("Enter the recovery email you used when creating the board.");
      return;
    }
    setRecoverBusy(true); setRecoverMessage("");
    try {
      const res = await recoverCode(email);
      setRecoverMessage(res.message);
    } catch {
      setRecoverMessage("Couldn't reach the board service. It may be waking up — try again in a minute.");
    } finally { setRecoverBusy(false); }
  }


  async function handleSaveRecoveryEmail() {
    const email = familyRecoveryEmail.trim();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      setRecoverySaveError("That recovery email doesn't look right — check it and try again.");
      return;
    }
    setRecoverySaveBusy(true); setRecoverySaveError("");
    try {
      const fam = await setRecoveryEmail(familyId, email);
      setFamilyRecoveryEmail(fam.recoveryEmail ?? email.toLowerCase());
      setToast("Recovery email saved ✓");
    } catch {
      setRecoverySaveError("Couldn't save the recovery email. The service may be waking up — try again in a minute.");
    } finally { setRecoverySaveBusy(false); }
  }

  // --- Web push notifications ---
  function urlB64ToUint8Array(base64String: string): Uint8Array {
    const padding = "=".repeat((4 - (base64String.length % 4)) % 4);
    const base64 = (base64String + padding).replace(/-/g, "+").replace(/_/g, "/");
    const raw = window.atob(base64);
    const out = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) out[i] = raw.charCodeAt(i);
    return out;
  }

  async function refreshPushState() {
    try {
      if (!("serviceWorker" in navigator) || !("PushManager" in window)) return;
      const reg = await navigator.serviceWorker.getRegistration();
      const sub = await reg?.pushManager.getSubscription();
      setPushEnabled(!!sub && Notification.permission === "granted");
    } catch { /* push state just stays off */ }
  }

  async function handleEnablePush() {
    setPushMessage("");
    if (!("serviceWorker" in navigator) || !("PushManager" in window) || !("Notification" in window)) {
      setPushMessage("This browser doesn't support phone notifications. On iPhone, tap Share → Add to Home Screen first, then open the app from the home-screen icon and try again.");
      return;
    }
    setPushBusy(true);
    try {
      const permission = await Notification.requestPermission();
      if (permission !== "granted") {
        setPushMessage("Notifications are blocked for this app. Allow them in your phone/browser settings, then tap Enable again.");
        return;
      }
      const { publicKey } = await getPushPublicKey();
      const reg = await navigator.serviceWorker.ready;
      const sub = await reg.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: urlB64ToUint8Array(publicKey) as BufferSource,
      });
      const json = sub.toJSON();
      if (!json.endpoint || !json.keys?.p256dh || !json.keys?.auth) {
        throw new Error("subscription missing keys");
      }
      await subscribePush(familyId, {
        endpoint: json.endpoint,
        keys: { p256dh: json.keys.p256dh, auth: json.keys.auth },
      });
      setPushEnabled(true);
      setPushMessage("Phone notifications on ✓ Reminders will pop up day before + 30 minutes before.");
    } catch {
      setPushMessage("Couldn't turn on notifications yet — the board service may still be waking up, or push isn't configured on the server. Try again in a minute.");
    } finally {
      setPushBusy(false);
    }
  }

  async function handleDisablePush() {
    setPushBusy(true);
    try {
      const reg = await navigator.serviceWorker.getRegistration();
      const sub = await reg?.pushManager.getSubscription();
      if (sub) {
        await unsubscribePush(sub.endpoint).catch(() => undefined);
        await sub.unsubscribe();
      }
      setPushEnabled(false);
      setPushMessage("Phone notifications off on this device. Email reminders still work.");
    } catch {
      setPushMessage("Couldn't turn notifications off — try again in a minute.");
    } finally {
      setPushBusy(false);
    }
  }

  async function onMemberPhoto(person: Person, file?: File) {
    if (!file || !familyId) return;
    const url = URL.createObjectURL(file);
    try {
      const dims = await new Promise<{ width: number; height: number }>((resolve, reject) => {
        const img = new Image();
        img.onload = () => resolve({ width: img.naturalWidth, height: img.naturalHeight });
        img.onerror = reject;
        img.src = url;
      });
      setPhotoCrop({ person, url, ...dims, zoom: 1, x: 0, y: 0 });
    } catch {
      URL.revokeObjectURL(url);
      setToast("Couldn't open that photo — try another one");
    }
  }

  function closePhotoCrop() {
    if (photoCrop) URL.revokeObjectURL(photoCrop.url);
    setPhotoCrop(null);
  }

  async function savePhotoCrop() {
    if (!photoCrop || !familyId) return;
    const { person } = photoCrop;
    setPhotoBusy(person);
    try {
      const photo = await cropPhotoToDataUrl(photoCrop);
      photoChangedAtRef.current[person] = Date.now();
      setMemberPhotos(prev => {
        const next = { ...prev, [person]: photo };
        try { localStorage.setItem(`snapnudge-photos:${familyId}`, JSON.stringify(next)); } catch { /* best-effort */ }
        return next;
      });
      closePhotoCrop();
      await setMemberPhoto(familyId, person, photo);
      // Verify from the server and merge, keeping the local copy if the
      // GET somehow lags behind the PUT.
      const serverPhotos = await listMemberPhotos(familyId).catch(() => null);
      if (serverPhotos) {
        setMemberPhotos(prev => {
          const merged = { ...serverPhotos, [person]: serverPhotos[person] ?? prev[person] ?? photo };
          try { localStorage.setItem(`snapnudge-photos:${familyId}`, JSON.stringify(merged)); } catch { /* best-effort */ }
          return merged;
        });
      }
      setToast(`Photo added for ${photoLabel(person)} ✓`);
    } catch {
      setToast("Couldn't add that photo — try another one");
    } finally {
      setPhotoBusy("");
    }
  }

  async function removeMemberPhoto(person: Person) {
    if (!familyId) return;
    setPhotoBusy(person);
    const previous = memberPhotos;
    const next = { ...memberPhotos };
    delete next[person];
    photoChangedAtRef.current[person] = Date.now();
    setMemberPhotos(next);
    try {
      await deleteMemberPhoto(familyId, person);
      try {
        localStorage.setItem(`snapnudge-photos:${familyId}`, JSON.stringify(next));
      } catch { /* cache is best-effort */ }
      setToast(`Photo removed for ${person}`);
    } catch {
      setMemberPhotos(previous);
      setToast("Couldn't remove the photo — try again");
    } finally {
      setPhotoBusy("");
    }
  }

  // Menu member editor opens with the current names; rows keep their
  // original name so a rename can carry items/photos over.
  useEffect(() => {
    if (screen === "menu") {
      setFamilyNameEdit(familyName);
      setMemberEdits(members.length > 0
        ? members.map(m => ({ original: m, name: m }))
        : [{ original: "", name: "" }]);
      setMembersError("");
    }
    if (screen === "settings") void refreshPushState();
    // Only on entering Menu — a background refresh must not wipe edits.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [screen]);

  async function handleSaveMembers() {
    const next = [...new Set(memberEdits.map(e => e.name.trim()).filter(Boolean))];
    if (next.length === 0) { setMembersError("Add at least one family member."); return; }
    if (next.some(m => m.toLowerCase() === "everyone")) {
      setMembersError('"Everyone" is reserved for whole-family items — use a real name.');
      return;
    }
    const renames: Record<string, string> = {};
    for (const edit of memberEdits) {
      const to = edit.name.trim();
      if (edit.original && to && edit.original !== to) renames[edit.original] = to;
    }
    const removed = members.filter(m => !next.includes(m) && !(m in renames));
    setMembersBusy(true); setMembersError("");
    try {
      const fam = await updateMembers(familyId, next, renames);
      const saved = fam.members ?? next;
      setMembers(saved);
      setMemberEdits(saved.map(m => ({ original: m, name: m })));
      try {
        localStorage.setItem(`snapnudge-members:${familyId}`, JSON.stringify(saved));
      } catch { /* cache is best-effort */ }
      // Mirror rename/remove locally; backend already updated its copies.
      const remap = (name?: string) => !name || name === "Everyone" ? name
        : renames[name] ?? (removed.includes(name) ? "Everyone" : name);
      const remapAssignees = (value?: string) => joinAssignees(
        parseAssignees(value)
          .filter(n => n !== "Everyone" && !removed.includes(n))
          .map(n => renames[n] ?? n));
      setItems(prev => prev.map(i => ({
        ...i, person: remap(i.person) ?? "Everyone",
        assignedTo: remapAssignees(i.assignedTo),
      })));
      setRoutines(prev => prev.map(r => ({
        ...r, person: remap(r.person) ?? "Everyone",
      })));
      if (!saved.includes(routinePerson)) setRoutinePerson("Everyone");
      if (!saved.includes(shopBuyer) && shopBuyer !== "Everyone") setShopBuyer("Everyone");
      setMemberPhotos(prev => {
        const photos: Record<string, string> = {};
        for (const [person, photo] of Object.entries(prev)) {
          if (removed.includes(person)) continue;
          const to = renames[person] ?? person;
          if (!(to in photos)) photos[to] = photo;
        }
        try {
          localStorage.setItem(`snapnudge-photos:${familyId}`, JSON.stringify(photos));
        } catch { /* cache is best-effort */ }
        return photos;
      });
      if (filter !== "All" && !saved.includes(filter)) setFilter("All");
      setToast("Family members saved ✓");
    } catch {
      setMembersError("Couldn't save members — the board may be waking up. Try again in a minute.");
    } finally { setMembersBusy(false); }
  }

  async function handleRotateInviteCode() {
    if (!window.confirm(
      "Get a new family code? Signed-in phones keep working, but anyone joining later will need the new code.")) return;
    try {
      const result = await rotateInviteCode(familyId);
      localStorage.setItem(INVITE_CODE_KEY, result.inviteCode);
      persistFamilyCookie(familyId, result.inviteCode);
      setInviteCode(result.inviteCode);
      setToast("New family code ready — share it only with your family");
    } catch {
      setToast("Couldn't change the family code — try again in a minute");
    }
  }

  function switchFamily() {
    if (!window.confirm("Log out? You'll need your family code to log back in.")) return;
    localStorage.removeItem(FAMILY_ID_KEY);
    localStorage.removeItem(INVITE_CODE_KEY);
    setAccessToken("");
    localStorage.removeItem(FAMILY_NAME_KEY);
    clearFamilyCookie();
    setFamilyId(""); setInviteCode(""); setFamilyName("");
    setItems([]); setRoutines([]); setMemberPhotos({}); setMembers([]); setFilter("All"); setOnline(null);
    setGoogleConnected(false); setConnectedSources([]); setGoogleConnections([]); setProposals([]); setSyncAdded([]); setLastSync(null);
    replaceScreen("board");
  }
  useEffect(() => {
    localStorage.setItem(SYNC_KEY, JSON.stringify({
      google: googleConnected, gmail: syncGmail, calendar: syncCalendar,
      connectedSources,
    }));
  }, [googleConnected, syncGmail, syncCalendar, connectedSources]);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => {
      setToast(""); setUndoItemIds([]); setUndoDoneItem(null);
    }, undoItemIds.length || undoDoneItem ? 8000 : 3500);
    return () => clearTimeout(t);
  }, [toast, undoItemIds, undoDoneItem]);

  // Member filter shows only that member's items; Everyone items
  // appear under All only, not under every member.
  const visible = useMemo(
    () => items.filter(i => i.category !== "shopping" && !i.done
      && (filter === "All" || i.person === filter || isAssignedTo(i, filter)))
               .sort((a, b) => (a.date + (a.time ?? "")).localeCompare(b.date + (b.time ?? ""))),
    [items, filter],
  );
  const selected = items.find(i => i.id === selectedId);
  const needsOwner = items.filter(i => i.category !== "shopping" && !i.done && parseAssignees(i.assignedTo).length === 0 && i.person !== "Everyone").length;
  // "Check what's finished" reminders are not things to buy; keep
  // them out of the shopping list and its count entirely.
  const shoppingItems = items.filter(i => i.category === "shopping"
    && i.title !== "Check what's finished at home");
  const shoppingOpen = shoppingItems.filter(i => !i.done).length;
  const toBuyPreview = shoppingItems.filter(i => !i.done
    && i.title !== "Check what's finished at home");
  const shoppingBought = shoppingItems.filter(i => i.done);
  const todayStr = iso(0);
  // Member filter applies to routines too; Everyone routines show under All.
  const visibleRoutines = routines
    .filter(r => filter === "All" || r.person === filter)
    .sort((a, b) =>
      Number(routineDueOn(b, todayStr)) - Number(routineDueOn(a, todayStr))
      || (a.time ?? "").localeCompare(b.time ?? "")
      || a.title.localeCompare(b.title));
  const routinesDueToday = visibleRoutines.filter(r => routineDueOn(r, todayStr));
  const routinesDoneToday = routinesDueToday
    .filter(r => r.lastDoneDate === todayStr).length;

  function startEditRoutine(routine: Routine) {
    setEditingRoutineId(routine.id);
    setRoutineTitle(routine.title);
    setRoutinePerson(PEOPLE.includes(routine.person) ? routine.person : "Everyone");
    setRoutineKind(routine.kind);
    setRoutineSchedule(routine.schedule);
    setRoutineDays(routine.daysOfWeek.length > 0 ? routine.daysOfWeek : [1, 3, 5]);
    setRoutineTime(routine.time ?? "");
    setRoutineReminder(routine.reminder);
    setRoutinesOpen(true);
  }
  function cancelEditRoutine() {
    setEditingRoutineId("");
    setRoutineTitle("");
  }

  async function handleAddRoutine() {
    const title = routineTitle.trim();
    if (!title) { setToast("Give the routine a name first"); return; }
    if (routineSchedule === "weekly" && routineDays.length === 0) {
      setToast("Pick at least one day of the week"); return;
    }
    if (!familyId || routineBusy) return;
    setRoutineBusy(true);
    const payload = {
      title, person: routinePerson, kind: routineKind,
      schedule: routineSchedule,
      daysOfWeek: routineSchedule === "weekly"
        ? [...routineDays].sort((a, b) => a - b).join(",") : undefined,
      time: routineTime || undefined, reminder: routineReminder,
    };
    try {
      if (editingRoutineId && isUuid(editingRoutineId)) {
        const saved = await updateRoutine(editingRoutineId, payload);
        setRoutines(prev => prev.map(r =>
          r.id === editingRoutineId ? toRoutine(saved) : r));
        setToast(`Routine saved ✓ ${title}`);
      } else if (editingRoutineId) {
        // Offline-only routine: edit the local copy.
        setRoutines(prev => prev.map(r => r.id === editingRoutineId ? {
          ...r, title, person: routinePerson, kind: routineKind,
          schedule: routineSchedule,
          daysOfWeek: routineSchedule === "weekly" ? [...routineDays] : [],
          time: routineTime || undefined, reminder: routineReminder,
        } : r));
        setToast(`Routine saved ✓ ${title}`);
      } else {
        const created = await addRoutine(familyId, payload);
        setRoutines(prev => [...prev, toRoutine(created)]);
        setToast(`Routine added ✓ ${title}`);
      }
      setEditingRoutineId("");
      setRoutineTitle("");
      setOnline(true);
    } catch {
      setToast(editingRoutineId
        ? "Couldn't save the routine — board may be waking up, try again"
        : "Couldn't add the routine — board may be waking up, try again");
    } finally { setRoutineBusy(false); }
  }

  async function handleTickRoutine(routine: Routine) {
    if (!routineDueOn(routine, todayStr)) return;
    // Optimistic tick/untick with the same streak rule as the backend.
    const doneToday = routine.lastDoneDate === todayStr;
    const optimistic: Routine = doneToday
      ? { ...routine, streak: Math.max(0, routine.streak - 1),
          lastDoneDate: routine.streak > 1
            ? previousRoutineDue(routine, todayStr) : undefined }
      : { ...routine,
          streak: routine.lastDoneDate === previousRoutineDue(routine, todayStr)
            ? routine.streak + 1 : 1,
          lastDoneDate: todayStr };
    setRoutines(prev => prev.map(r => r.id === routine.id ? optimistic : r));
    if (!doneToday) {
      setToast(optimistic.streak > 1
        ? `Done ✓ ${routine.title} — 🔥 ${optimistic.streak} in a row`
        : `Done ✓ ${routine.title}`);
    }
    if (!isUuid(routine.id)) return;
    try {
      const saved = await tickRoutine(routine.id, todayStr);
      setRoutines(prev => prev.map(r => r.id === routine.id ? toRoutine(saved) : r));
      setOnline(true);
    } catch { setOnline(false); }
  }

  async function handleDeleteRoutine(routine: Routine) {
    if (!window.confirm(`Delete routine "${routine.title}"?`)) return;
    if (editingRoutineId === routine.id) cancelEditRoutine();
    setRoutines(prev => prev.filter(r => r.id !== routine.id));
    setToast("Routine deleted");
    if (!isUuid(routine.id)) return;
    try { await deleteRoutine(routine.id); setOnline(true); }
    catch { setOnline(false); }
  }

  // Photo reads with a title + date auto-save straight to the board
  // (Undo toast) even at moderate confidence — uploading a photo
  // should just add the event; only missing title/date or a very
  // unsure read (<0.5) goes to confirm first.
  async function handleExtraction(result: ExtractionDraft, imageUrl?: string) {
    const extracted = draftFromExtraction(result, PEOPLE, imageUrl);
    const confident = shouldAutoSave(result, extracted);
    if (confident) {
      await saveDraft(extracted, true);
    } else {
      setConfirmQueue([]);
      setDraft(extracted);
      setScreen("confirm");
    }
  }

  async function onPhoto(file: File | undefined, mode?: "shopping") {
    if (!file || extracting) return;
    setExtracting(true); setExtractNote("");
    let imageUrl = "";
    try {
      const photo = await readPhotoForExtraction(file);
      imageUrl = photo.imageUrl;
      const result = await extractPhoto(photo.base64, photo.mimeType, iso(0), [...PEOPLE], mode);
      await handleExtraction(result, imageUrl);
    } catch (e) {
      // AI unavailable/failed after server retries: manual confirm,
      // showing the server's reason (busy/unreadable/…) when it sent one.
      if (!imageUrl) imageUrl = URL.createObjectURL(file);
      setDraft({
        ...emptyDraft(), imageUrl,
        category: mode === "shopping" ? "shopping" : "school",
        date: mode === "shopping" ? "" : iso(1),
        actionNeeded: mode === "shopping" ? "Buy" : "",
        sourceText: `Photo: ${file.name}`,
      });
      setConfirmQueue([]);
      setScreen("confirm");
      setExtractNote(e instanceof Error && e.message && !e.message.startsWith("API ")
        ? e.message
        : "AI couldn't read this photo — check and fill the fields below.");
    } finally {
      setExtracting(false);
      if (fileRef.current) fileRef.current.value = "";
      if (shopFileRef.current) shopFileRef.current.value = "";
    }
  }

  // Multiple photos at once: read each one in turn (sequential, so
  // the AI service isn't hammered), auto-save the title+date reads,
  // and queue the unsure ones to confirm one by one.
  async function onPhotos(files: FileList | null, mode?: "shopping") {
    const list = files ? Array.from(files) : [];
    if (list.length === 0 || extracting) return;
    if (list.length === 1) { await onPhoto(list[0], mode); return; }
    setExtracting(true); setExtractNote("");
    setPhotoProgress({ done: 0, total: list.length });
    const queue: Array<{ draft: Draft; note: string }> = [];
    const savedIds: string[] = [];
    try {
      for (let i = 0; i < list.length; i++) {
        const file = list[i];
        let imageUrl = "";
        try {
          const photo = await readPhotoForExtraction(file);
          imageUrl = photo.imageUrl;
          const result = await extractPhoto(photo.base64, photo.mimeType, iso(0), [...PEOPLE], mode);
          const extracted = draftFromExtraction(result, PEOPLE, imageUrl);
          const confident = shouldAutoSave(result, extracted);
          if (confident) {
            const saved = await saveDraft(extracted, true, { stay: true });
            if (saved) savedIds.push(saved.id);
            else queue.push({ draft: extracted, note: "" });
          } else {
            queue.push({ draft: extracted, note: "" });
          }
        } catch (e) {
          if (!imageUrl) imageUrl = URL.createObjectURL(file);
          queue.push({
            draft: {
              ...emptyDraft(), imageUrl,
              category: mode === "shopping" ? "shopping" : "school",
              date: mode === "shopping" ? "" : iso(1),
              actionNeeded: mode === "shopping" ? "Buy" : "",
              sourceText: `Photo: ${file.name}`,
            },
            note: e instanceof Error && e.message && !e.message.startsWith("API ")
              ? e.message
              : "AI couldn't read this photo — check and fill the fields below.",
          });
        }
        setPhotoProgress({ done: i + 1, total: list.length });
      }
    } finally {
      setExtracting(false);
      setPhotoProgress(null);
      if (fileRef.current) fileRef.current.value = "";
      if (shopFileRef.current) shopFileRef.current.value = "";
    }
    const addedNote = savedIds.length
      ? `Added ✓ ${savedIds.length} item${savedIds.length === 1 ? "" : "s"} from photos`
      : "";
    if (queue.length > 0) {
      setConfirmQueue(queue.slice(1));
      setDraft(queue[0].draft);
      setExtractNote(queue[0].note);
      setScreen("confirm");
      setUndoItemIds(savedIds);
      setToast(addedNote
        ? `${addedNote} — ${queue.length} need${queue.length === 1 ? "s" : ""} a check`
        : `${queue.length} photo${queue.length === 1 ? "" : "s"} need a check`);
    } else {
      const landing = mode === "shopping" ? "shopping" : "board";
      if (screenRef.current !== landing) setScreen(landing);
      setUndoItemIds(savedIds);
      setToast(addedNote || "No items added from those photos");
    }
  }

  // Confirm queue: save/discard the photo on screen, then show the
  // next unsure one; after the last, land back on the board.
  function advanceConfirmQueue(message: string) {
    const [next, ...rest] = confirmQueue;
    if (next) {
      setConfirmQueue(rest);
      setDraft(next.draft);
      setExtractNote(next.note);
      setToast(`${message} — ${rest.length + 1} photo${rest.length === 0 ? "" : "s"} left to check`);
    } else {
      const landing = draft.category === "shopping" ? "shopping" : "board";
      setConfirmQueue([]);
      setDraft(emptyDraft()); setExtractNote("");
      replaceScreen(landing);
      setToast(message);
    }
  }
  async function saveConfirmDraft() {
    if (editingProposalIndex >= 0) {
      const proposal = proposals[editingProposalIndex];
      if (!draft.title.trim()) { setToast("Give it a title first"); return; }
      const saved = await saveDraft(draft, false, { stay: true });
      if (saved && proposal) {
        setProposals(prev => prev.filter((_, i) => i !== editingProposalIndex));
        setSyncAdded(prev => [...prev, { item: saved, source: proposal.source, connectionId: proposal.connectionId, memberName: proposal.memberName }]);
      }
      setEditingProposalIndex(-1);
      setDraft(emptyDraft()); setExtractNote("");
      replaceScreen("automatic");
      if (saved) setToast(`Added ✓ ${saved.title} — reminder set day before + 30 min before`);
      return;
    }
    if (confirmQueue.length === 0) { await saveDraft(); return; }
    if (!draft.title.trim()) { setToast("Give it a title first"); return; }
    const saved = await saveDraft(draft, false, { stay: true });
    if (saved) advanceConfirmQueue(`Saved ✓ ${saved.title}`);
  }
  function discardConfirmDraft() {
    if (editingProposalIndex >= 0) {
      // Cancelling an edit keeps the proposal untouched below.
      setEditingProposalIndex(-1);
      setDraft(emptyDraft()); setExtractNote("");
      replaceScreen("automatic");
      setToast("Edit cancelled — item still needs a check");
      return;
    }
    if (confirmQueue.length === 0) {
      setDraft(emptyDraft()); setExtractNote(""); replaceScreen("board");
      return;
    }
    advanceConfirmQueue("Discarded");
  }

  async function onPasteExtract() {
    const text = pasteText.trim();
    if (!text || extracting) return;
    setExtracting(true); setExtractNote("");
    try {
      const result = await extractText(text, iso(0), [...PEOPLE]);
      await handleExtraction(result);
    } catch {
      setConfirmQueue([]);
      setDraft(draftFromText(text, PEOPLE));
      setExtractNote("AI couldn't read that text — drafted from keywords instead. Check every field.");
      setScreen("confirm");
    } finally {
      setExtracting(false);
    }
  }

  async function saveDraft(
    toSave: Draft = draft, auto = false, opts: { stay?: boolean } = {},
  ): Promise<BoardItem | null> {
    if (!toSave.title.trim()) { setToast("Give it a title first"); return null; }
    const localItem: BoardItem = {
      id: `item-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`, title: toSave.title.trim(), person: toSave.person,
      hosts: toSave.hosts.trim() || undefined,
      category: toSave.category, date: toSave.date, time: toSave.time || undefined,
      location: toSave.location || undefined, amount: toSave.amount || undefined,
      actionNeeded: toSave.actionNeeded || undefined, assignedTo: toSave.assignedTo || "Everyone",
      done: false, sourceText: toSave.sourceText || undefined,
      source: toSave.source, sourceMember: toSave.sourceMember,
    };
    let saved = localItem;
    let synced = false;
    if (familyId) {
      setSyncing(true);
      try {
        const created = await apiAddItem(familyId, {
          title: localItem.title, person: localItem.person, hosts: localItem.hosts,
          category: localItem.category,
          date: localItem.date || undefined, time: timeForApi(toSave.time),
          location: localItem.location, amount: localItem.amount,
          actionNeeded: localItem.actionNeeded,
          assignedTo: localItem.assignedTo || "Everyone",
          done: false, sourceText: localItem.sourceText,
          source: localItem.source, sourceMember: localItem.sourceMember,
        });
        saved = toBoardItem(created);
        synced = true; setOnline(true);
      } catch { setOnline(false); }
      finally { setSyncing(false); }
    }
    setItems(prev => [...prev, saved]);
    // Batch/queue saves stay put: caller handles navigation + toast.
    if (opts.stay) return saved;
    setDraft(emptyDraft()); setPasteText(""); setExtractNote("");
    // From confirm, replace it (back skips the finished form); an
    // auto-save that lands on a different screen pushes, so back
    // returns to where the photo/voice started.
    const landing = saved.category === "shopping" ? "shopping" : "board";
    if (screenRef.current === "confirm" || screenRef.current === landing) {
      replaceScreen(landing);
    } else {
      setScreen(landing);
    }
    if (auto && synced) {
      setUndoItemIds([saved.id]);
      setToast(saved.category === "shopping"
        ? `Added ✓ ${saved.title} to the shopping list`
        : `Added ✓ ${saved.title} — reminder set day before + 30 min before`);
    } else if (auto) {
      setUndoItemIds([saved.id]);
      setToast(`Added ✓ ${saved.title} on this phone (offline — reminder starts once synced)`);
    } else {
      setUndoItemIds([]);
      setToast(synced
        ? `Saved — assigned to ${assigneeLabel(toSave.assignedTo)}`
        : "Saved on this phone (offline — will need re-adding when back online)");
    }
    return saved;
  }

  async function undoAutoSave() {
    const ids = undoItemIds;
    if (ids.length === 0) return;
    setUndoItemIds([]); setToast("");
    setItems(prev => prev.filter(i => !ids.includes(i.id)));
    for (const id of ids) {
      if (!isUuid(id)) continue;
      try { await apiDeleteItem(id); setOnline(true); }
      catch { setOnline(false); }
    }
  }

  function updateItem(id: string, patch: Partial<BoardItem>) {
    setItems(prev => prev.map(i => (i.id === id ? { ...i, ...patch } : i)));
  }

  // Edit everywhere: board items, shopping items (incl. bought and
  // check reminders) and sync-added items all open this same form.
  function startEditItem(item: BoardItem) {
    setEditingItemId(item.id);
    setItemEditError("");
    setItemEdit({
      title: item.title,
      person: PEOPLE.includes(item.person) ? item.person : "Everyone",
      hosts: item.hosts ?? "", category: item.category,
      date: item.date, time: item.time ?? "",
      location: item.location ?? "", amount: item.amount ?? "",
      actionNeeded: item.actionNeeded ?? "",
      assignedTo: item.assignedTo || "Everyone",
      sourceText: item.sourceText ?? "",
    });
  }
  function cancelEditItem() {
    setEditingItemId("");
    setItemEditError("");
  }
  async function saveEditItem(item: BoardItem) {
    const title = itemEdit.title.trim();
    if (!title) { setItemEditError("Give it a title first."); return; }
    if (itemEdit.category !== "shopping" && !isValidIsoDate(itemEdit.date)) {
      setItemEditError("Pick a date (shopping items can leave it blank).");
      return;
    }
    if (itemEdit.time.trim() && !timeForApi(itemEdit.time)) {
      setItemEditError("Time should look like 3:00pm or 15:00.");
      return;
    }
    const patch: Partial<BoardItem> = {
      title, person: itemEdit.person,
      hosts: itemEdit.hosts.trim() || undefined,
      category: itemEdit.category, date: itemEdit.date,
      time: timeForApi(itemEdit.time),
      location: itemEdit.location.trim() || undefined,
      amount: itemEdit.amount.trim() || undefined,
      actionNeeded: itemEdit.actionNeeded.trim() || undefined,
      assignedTo: itemEdit.assignedTo || "Everyone",
    };
    setItemEditBusy(true); setItemEditError("");
    try {
      if (isUuid(item.id)) {
        const saved = await apiUpdateItem(item.id, {
          title, person: itemEdit.person, hosts: itemEdit.hosts.trim(),
          category: itemEdit.category, date: itemEdit.date,
          time: timeForApi(itemEdit.time) ?? "",
          location: itemEdit.location.trim(), amount: itemEdit.amount.trim(),
          actionNeeded: itemEdit.actionNeeded.trim(),
          assignedTo: itemEdit.assignedTo || "Everyone",
        });
        updateItem(item.id, toBoardItem(saved));
        setSyncAdded(prev => prev.map(a => a.item.id === item.id
          ? { ...a, item: toBoardItem(saved) } : a));
        setOnline(true);
      } else {
        updateItem(item.id, patch);
      }
      setEditingItemId("");
      setToast(`Saved changes ✓ ${title}`);
    } catch (e) {
      // Keep the form open with the typed values — nothing is lost.
      setOnline(false);
      setItemEditError(e instanceof Error && e.message && !e.message.startsWith("API ")
        ? e.message
        : "Couldn't save — the board may be waking up. Your edits are still here; try Save again.");
    } finally { setItemEditBusy(false); }
  }

  async function handleSaveFamilyName() {
    const name = familyNameEdit.trim();
    if (!name || familyNameBusy) return;
    setFamilyNameBusy(true);
    try {
      const fam = await updateFamilyName(familyId, name);
      const saved = fam.name ?? name;
      setFamilyName(saved);
      setFamilyNameEdit(saved);
      try { localStorage.setItem(FAMILY_NAME_KEY, saved); } catch { /* best-effort */ }
      setOnline(true);
      setToast("Board name saved ✓");
    } catch {
      setOnline(false);
      setToast("Couldn't save the board name — board may be waking up, try again");
    } finally { setFamilyNameBusy(false); }
  }

  // Mutations go to the backend when the item exists there (UUID id);
  // seed/offline-only items update locally. Failures fall back to local
  // update + offline flag so the board never blocks on the network.
  async function assignOwner(item: BoardItem, assignedTo: string) {
    updateItem(item.id, { assignedTo });
    setToast(`Assigned to ${assigneeLabel(assignedTo)}`);
    if (!isUuid(item.id)) return;
    try { updateItem(item.id, toBoardItem(await apiAssignItem(item.id, assignedTo))); setOnline(true); }
    catch { setOnline(false); }
  }

  async function toggleDone(item: BoardItem, stay = false) {
    updateItem(item.id, { done: !item.done });
    if (!item.done && item.category !== "shopping") {
      setUndoItemIds([]);
      setUndoDoneItem({ ...item, done: true });
      setToast(item.category === "bill"
        ? "Paid ✓ — removed from Home"
        : "Done ✓ — removed from Home");
    } else if (item.done) {
      setUndoDoneItem(null);
    }
    if (!stay) replaceScreen("board");
    if (!isUuid(item.id)) return;
    try { updateItem(item.id, toBoardItem(await toggleDoneItem(item.id))); setOnline(true); }
    catch { setOnline(false); }
  }

  async function removeItem(item: BoardItem, stay = false) {
    setItems(prev => prev.filter(i => i.id !== item.id));
    if (!stay) replaceScreen("board");
    setToast("Deleted");
    if (!isUuid(item.id)) return;
    try { await apiDeleteItem(item.id); setOnline(true); }
    catch { setOnline(false); }
  }

  async function clearBought() {
    const bought = shoppingBought;
    if (bought.length === 0 || clearingBought) return;
    if (!window.confirm(`Delete all ${bought.length} bought item${bought.length === 1 ? "" : "s"}?`)) return;
    const ids = new Set(bought.map(i => i.id));
    setClearingBought(true);
    setItems(prev => prev.filter(i => !ids.has(i.id)));
    setBoughtOpen(false);
    setToast(`Cleared ${bought.length} bought ✓`);
    const results = await Promise.allSettled(
      bought.filter(i => isUuid(i.id)).map(i => apiDeleteItem(i.id)),
    );
    setOnline(results.every(r => r.status === "fulfilled"));
    setClearingBought(false);
  }

  // Sync auto-saves like photo extraction: proposals with a title and a
  // valid date go straight to the board (duplicates already on the board,
  // or repeated within the same sync, are skipped) and land in an
  // "Added ✓" list with Undo per item. Only proposals missing a title
  // or date stay behind as Add/Dismiss confirm cards.
  // auto=true is the silent on-open sync: no error banner, no confirm
  // cards, toast only when something new was added. Manual Sync now
  // (automatic screen) keeps the full Added/Needs-a-check feedback.
  async function handleGoogleSync(auto = false) {
    if (!familyId || googleSyncInFlight.current || googleSources.length === 0) return;
    googleSyncInFlight.current = true;
    setGoogleSyncing(true); if (!auto) setGoogleSyncError("");
    try {
      const { proposals: found, counts } =
        await syncGoogle(familyId, [...PEOPLE], googleSources);
      // Dedupe against the board as the server has it, not just this
      // phone's possibly-stale copy; fall back to local items if the
      // list call fails.
      let existing = items;
      try {
        existing = (await listItems(familyId)).map(toBoardItem);
        setItems(existing); setOnline(true);
      } catch { /* keep local items for dedupe */ }
      const seen = new Set(existing.flatMap(i => dedupeKeys(i.title, i.date, i.time, i.location, i.person, i.category)));
      const added: SyncAddedItem[] = [];
      const needsConfirm: GoogleProposal[] = [];
      let skipped = 0;
      let addFailed = false;
      for (const proposal of found) {
        const title = (proposal.title ?? "").trim();
        if (!title || !isValidIsoDate(proposal.date)) {
          needsConfirm.push(proposal);
          continue;
        }
        const keys = dedupeKeys(title, proposal.date, proposal.time,
          proposal.location, proposal.person, proposal.category);
        if (keys.some(k => seen.has(k))) { skipped++; continue; }
        const d = draftFromExtraction(proposal, PEOPLE);
        try {
          const created = await apiAddItem(familyId, {
            title: d.title, person: d.person, hosts: d.hosts || undefined,
            category: d.category, date: d.date,
            time: timeForApi(d.time), location: d.location || undefined,
            amount: d.amount || undefined, actionNeeded: d.actionNeeded || undefined,
            assignedTo: d.assignedTo || "Everyone",
            done: false, sourceText: d.sourceText || undefined,
            source: proposal.source, sourceMember: proposal.memberName,
          });
          const item = toBoardItem(created);
          added.push({ item, source: proposal.source, connectionId: proposal.connectionId, memberName: proposal.memberName });
          keys.forEach(k => seen.add(k));
        } catch {
          // Keep it as a confirm card so Add can be retried.
          addFailed = true;
          needsConfirm.push(proposal);
        }
      }
      if (added.length > 0) {
        setItems(prev => [...prev, ...added.map(a => a.item)]);
        setOnline(true);
      }
      if (addFailed) setOnline(false);
      // Record the outcome for Settings (auto syncs too): only the
      // sources the server actually read (counts keys — a ticked but
      // ungranted source was not synced and must not show "0 added"),
      // and only items this sync newly added. Reported to the server
      // so its stamp covers the hourly job and every phone alike.
      const syncedSources = (Object.keys(counts) as GoogleSource[])
        .filter(s => s === "gmail" || s === "calendar");
      const result: LastSyncResult = { at: new Date().toISOString() };
      const addedBySource: Partial<Record<GoogleSource, number>> = {};
      for (const source of syncedSources) {
        const addedHere = added.filter(a => a.source === source).length;
        addedBySource[source] = addedHere;
        result[source] = { added: addedHere };
      }
      if (syncedSources.length > 0) {
        setLastSync(result);
        try {
          localStorage.setItem(`snapnudge-last-sync:${familyId}`, JSON.stringify(result));
        } catch { /* storage full/blocked: server stamp still lands */ }
        // Per-connection breakdown so each member's Settings row
        // shows their own last sync, not the family total.
        const perConnection = [...new Set(
          added.map(a => a.connectionId).filter(Boolean) as string[])]
          .map(connectionId => ({
            connectionId,
            ...(syncedSources.includes("gmail") ? { gmailAdded:
              added.filter(a => a.connectionId === connectionId
                && a.source === "gmail").length } : {}),
            ...(syncedSources.includes("calendar") ? { calendarAdded:
              added.filter(a => a.connectionId === connectionId
                && a.source === "calendar").length } : {}),
          }));
        void reportGoogleSyncResult(familyId, addedBySource, perConnection)
          .then(({ googleLastSyncAtMillis }) => {
            const stamped = {
              ...result,
              at: new Date(googleLastSyncAtMillis).toISOString(),
            };
            setLastSync(prev =>
              !prev || stamped.at >= prev.at ? stamped : prev);
          })
          .catch(() => { /* local copy above still shows this sync */ });
      }
      if (!auto) {
        setSyncAdded(added);
        setSyncSkippedDuplicates(skipped);
        setProposals(needsConfirm);
        setGoogleSyncedOnce(true);
      }
      setGoogleConnected(true);
      if (added.length > 0) {
        setToast(`Added ✓ ${added.length} from sync — reminder set day before + 30 min before`);
      } else if (!auto && skipped > 0 && needsConfirm.length === 0) {
        setToast("Already on the board — duplicates skipped ✓");
      }
    } catch {
      if (!auto) {
        setGoogleSyncError("Sync didn't work — Google may not be set up yet, or the board is waking up. Try again in a minute.");
      }
    } finally {
      googleSyncInFlight.current = false;
      setGoogleSyncing(false);
    }
  }

  // One-time connect, then it picks up on its own: silent auto-sync on
  // app open when Google is connected, throttled to once per 30
  // minutes per board (timestamp survives closing the app). Waits for
  // the board to answer (online) so members/connected state are fresh.
  useEffect(() => {
    if (!familyId || !googleConnected || online !== true) return;
    if (autoSyncAttemptedFor.current === familyId) return;
    autoSyncAttemptedFor.current = familyId;
    const key = `snapnudge-google-autosync:${familyId}`;
    const last = Number(localStorage.getItem(key) ?? 0);
    if (Date.now() - last < 30 * 60_000) return;
    localStorage.setItem(key, String(Date.now()));
    void handleGoogleSync(true);
    // handleGoogleSync reads current state; run once per open only.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [familyId, googleConnected, online]);

  // Disconnect ONE member's connection; everyone else keeps syncing.
  async function handleDisconnectGoogle(conn?: GoogleConnectionSummary) {
    if (!familyId || googleDisconnectBusy) return;
    const who = conn ? `${conn.memberName}'s Google` : "Google";
    if (!window.confirm(`Disconnect ${who}? Their hourly sync stops until they connect again. Other members keep syncing, and items already on the board stay.`)) return;
    setGoogleDisconnectBusy(true);
    try {
      const result = await disconnectGoogle(familyId, conn?.id);
      const remaining = conn
        ? googleConnections.filter(c => c.id !== conn.id) : [];
      setGoogleConnections(remaining);
      setGoogleConnected(result.connected && remaining.length > 0);
      setConnectedSources([...new Set(remaining.flatMap(c => c.sources))]);
      if (remaining.length === 0) {
        setProposals([]); setSyncAdded([]); setSyncSkippedDuplicates(0);
        setGoogleSyncedOnce(false); setLastSync(null);
        localStorage.removeItem(`snapnudge-last-sync:${familyId}`);
        localStorage.removeItem(`snapnudge-google-autosync:${familyId}`);
        autoSyncAttemptedFor.current = "";
      }
      setGoogleSyncError("");
      setToast(`${who} disconnected ✓`);
      void refreshItems(familyId, true);
    } catch {
      setToast("Couldn't disconnect — board may be waking up. Try again in a minute.");
    } finally { setGoogleDisconnectBusy(false); }
  }

  async function undoSyncAdded(entry: SyncAddedItem) {
    setSyncAdded(prev => prev.filter(a => a.item.id !== entry.item.id));
    setItems(prev => prev.filter(i => i.id !== entry.item.id));
    if (!isUuid(entry.item.id)) return;
    try { await apiDeleteItem(entry.item.id); setOnline(true); }
    catch {
      setOnline(false);
      setSyncAdded(prev => [...prev, entry]);
      setItems(prev => [...prev, entry.item]);
      setGoogleSyncError("Couldn't undo that one — board may be waking up. Try Undo again.");
    }
  }

  async function addProposal(proposal: GoogleProposal, index: number) {
    const d = draftFromExtraction(proposal, PEOPLE);
    try {
      const created = await apiAddItem(familyId, {
        title: d.title, person: d.person, hosts: d.hosts || undefined,
        category: d.category, date: d.date,
        time: timeForApi(d.time), location: d.location || undefined,
        amount: d.amount || undefined, actionNeeded: d.actionNeeded || undefined,
        assignedTo: d.assignedTo || "Everyone",
        done: false, sourceText: d.sourceText || undefined,
        source: proposal.source, sourceMember: proposal.memberName,
      });
      const item = toBoardItem(created);
      setItems(prev => [...prev, item]);
      setSyncAdded(prev => [...prev, { item, source: proposal.source, connectionId: proposal.connectionId, memberName: proposal.memberName }]);
      setOnline(true);
      setProposals(prev => prev.filter((_, i) => i !== index));
      setToast(`Added ✓ ${d.title} — reminder set day before + 30 min before`);
    } catch {
      setOnline(false);
      setGoogleSyncError("Couldn't add that one — board may be waking up. Try Add again.");
    }
  }

  function editProposal(proposal: GoogleProposal, index: number) {
    setEditingProposalIndex(index);
    setConfirmQueue([]);
    setDraft({ ...draftFromExtraction(proposal, PEOPLE),
      source: proposal.source, sourceMember: proposal.memberName });
    setExtractNote("");
    setScreen("confirm");
  }

  async function addShoppingItem() {
    const name = shopName.trim();
    if (!name) { setToast("What do you need to buy?"); return; }
    const qty = shopQty.trim();
    setShopName(""); setShopQty("");
    await saveDraft({
      ...emptyDraft(),
      title: qty ? `${name} × ${qty}` : name,
      person: "Everyone", category: "shopping", date: "",
      actionNeeded: "Buy", assignedTo: shopBuyer,
      sourceText: "Added to shopping list",
    });
  }

  // Frequent staples as one-tap chips; recent bought (done) items join
  // the chips too, so the list learns the household's usuals.
  const FREQUENT = ["Milk", "Eggs", "Bread", "Rice", "Dal", "Oil", "Soap", "Detergent", "Curd", "Onions", "Potatoes", "Toilet paper"];
  const frequentChips = [...new Set([
    ...shoppingItems.filter(i => i.done).map(i => i.title.replace(/\s*×.*$/, "").trim()),
    ...FREQUENT,
  ])].filter(name => name
    && !shoppingItems.some(i => !i.done
      && i.title.replace(/\s*×.*$/, "").trim().toLowerCase() === name.toLowerCase()))
    .slice(0, 14);

  async function quickAddShopping(name: string) {
    await saveDraft({
      ...emptyDraft(), title: name, person: "Everyone",
      category: "shopping", date: "", actionNeeded: "Buy",
      assignedTo: shopBuyer, sourceText: "Quick add — finished at home",
    }, true);
  }

  // Nudge to check what's finished: one dated shopping item per
  // selected day at the chosen time, so existing day-before +
  // 30-minutes-before email/push reminders fire. Duplicate-safe.
  const CHECK_DAYS: [number, string][] = [[1, "Mon"], [2, "Tue"], [3, "Wed"], [4, "Thu"], [5, "Fri"], [6, "Sat"], [0, "Sun"]];
  const CHECK_TIMES: [string, string][] = [["08:00", "8am"], ["09:00", "9am"], ["10:00", "10am"], ["18:00", "6pm"]];
  const selectedCheckDays = CHECK_DAYS.filter(([d]) => checkDays.includes(d));
  const checkDaysLabel = selectedCheckDays.map(([, label]) => label).join(", ");
  const checkTimeLabel = CHECK_TIMES.find(([t]) => t === checkTime)?.[1] ?? "10am";

  function toggleCheckDay(day: number) {
    setCheckDays(prev => prev.includes(day) ? prev.filter(d => d !== day) : [...prev, day]);
  }

  async function addWeeklyCheck() {
    if (selectedCheckDays.length === 0) {
      setToast("Pick at least one day");
      return;
    }
    const now = new Date();
    const [h, m] = checkTime.split(":").map(Number);
    const plannedDates = new Set<string>();
    let added = 0;
    let skipped = 0;
    for (const [day] of selectedCheckDays) {
      let offset = (day - now.getDay() + 7) % 7;
      if (offset === 0 && (now.getHours() > h || (now.getHours() === h && now.getMinutes() >= m))) offset = 7;
      const date = iso(offset);
      const existing = plannedDates.has(date) || items.some(i => i.category === "shopping" && !i.done
        && i.title === "Check what's finished at home" && i.date === date && i.time === checkTime);
      if (existing) { skipped += 1; continue; }
      plannedDates.add(date);
      await saveDraft({
        ...emptyDraft(), title: "Check what's finished at home",
        person: "Everyone", category: "shopping", date,
        time: checkTime, actionNeeded: "Check what's finished — add it to the shopping list",
        assignedTo: "Everyone", sourceText: "Shopping check reminder",
      }, true);
      added += 1;
    }
    if (added > 1) setUndoItemIds([]); // Undo would only remove the last one
    if (added === 0) {
      setToast(`Already set ✓ ${checkDaysLabel} ${checkTimeLabel}`);
    } else if (skipped > 0) {
      setToast(`Added ✓ ${added} reminder${added === 1 ? "" : "s"} — ${checkDaysLabel} ${checkTimeLabel} (${skipped} already set)`);
    } else {
      setToast(`Added ✓ ${checkDaysLabel} ${checkTimeLabel} — check what's finished`);
    }
  }

  function speak(text: string) {
    try {
      if ("speechSynthesis" in window) {
        window.speechSynthesis.cancel();
        window.speechSynthesis.speak(new SpeechSynthesisUtterance(text));
      }
    } catch { /* toast/note still shows it */ }
  }

  // "What's due today" / shopping list answered locally; anything else
  // goes through the same AI text extraction as paste (auto-save when
  // confident, confirm otherwise).
  async function handleVoice(transcript: string) {
    const lower = transcript.toLowerCase();
    setVoiceNote(`Heard: "${transcript}"`);
    if (/what.*(due|on).*(today)|today.*(due|plan)/.test(lower)) {
      const due = items.filter(i => i.category !== "shopping" && !i.done && i.date && i.date <= iso(0));
      const text = due.length === 0
        ? "Nothing due today. You're all caught up."
        : `Due today: ${due.map(i => i.title + (i.time ? ` at ${i.time}` : "")).join("; ")}.`;
      setVoiceNote(text); setToast(text); speak(text);
      return;
    }
    if (/shopping list|need to buy|what.*buy/.test(lower)) {
      const open = shoppingItems.filter(i => !i.done);
      const text = open.length === 0
        ? "Shopping list is empty."
        : `Shopping list: ${open.map(i => i.title).join(", ")}.`;
      setVoiceNote(text); setToast(text); speak(text);
      setScreen("shopping");
      return;
    }
    // "Add milk to buy tomorrow" auto-adds to shopping, assigned
    // Everyone — no confirm screen, no owner picking.
    const shopMatch = lower.match(/^(?:please\s+)?add\s+(.+?)(?:\s+to\s+(?:buy|the shopping list|shopping))?(?:\s+(tomorrow|today))?\.?$/);
    const shopItem = shopMatch?.[1]?.trim();
    if (shopItem && (/\b(buy|shopping|groceries)\b/.test(lower)
      || /^(milk|eggs|bread|rice|dal|oil|soap|detergent|curd|onions|potatoes|toilet paper)\b/.test(shopItem))) {
      const title = shopItem.charAt(0).toUpperCase() + shopItem.slice(1);
      await saveDraft({
        ...emptyDraft(), title, person: "Everyone", category: "shopping",
        date: shopMatch?.[2] === "tomorrow" ? iso(1) : "",
        actionNeeded: "Buy", assignedTo: "Everyone",
        sourceText: `Voice: "${transcript}"`,
      }, true);
      return;
    }
    setExtracting(true); setExtractNote("");
    try {
      const result = await extractText(transcript, iso(0), [...PEOPLE]);
      await handleExtraction(result);
    } catch {
      setConfirmQueue([]);
      setDraft(draftFromText(transcript, PEOPLE));
      setExtractNote("AI couldn't read that — drafted from keywords instead. Check every field.");
      setScreen("confirm");
    } finally { setExtracting(false); }
  }

  function combinedVoiceTranscript() {
    return `${finalTranscriptRef.current} ${interimTranscriptRef.current}`
      .replace(/\s+/g, " ").trim();
  }

  function clearVoiceTimeout() {
    if (voiceTimeoutRef.current !== null) {
      window.clearTimeout(voiceTimeoutRef.current);
      voiceTimeoutRef.current = null;
    }
  }

  // iPad/iPhone Safari voice recognition is unreliable even when the
  // API exists, so every failure lands here instead of dead-ending:
  // dictate with the keyboard microphone into a field, then Add runs
  // the exact same command handling as a heard transcript.
  function openVoiceFallback(note?: string) {
    clearVoiceTimeout();
    recognitionRef.current = null;
    finalTranscriptRef.current = "";
    interimTranscriptRef.current = "";
    setVoiceTranscript("");
    setListening(false);
    setVoiceStopping(false);
    setVoiceFallbackOpen(true);
    setVoiceNote(note ?? (isAppleTouchDevice()
      ? "Say it doesn't work in iPad/iPhone Safari — tap the box below, tap the 🎤 microphone on your keyboard, and dictate instead."
      : "Voice isn't available in this browser — tap the box below and type or dictate with your keyboard microphone."));
  }

  function submitVoiceFallback() {
    const text = voiceFallbackText.trim();
    if (!text) return;
    setVoiceFallbackText("");
    setVoiceFallbackOpen(false);
    void handleVoice(text);
  }

  function startVoice() {
    if (recognitionRef.current) return;
    const Ctor = speechRecognitionCtor();
    if (!Ctor) {
      openVoiceFallback();
      return;
    }
    try {
      const rec = new Ctor();
      rec.lang = "en-US";
      rec.interimResults = true;
      // Continuous mode is a common iPad Safari failure; single-shot
      // ends on its own after a pause there. Chrome/Android keep
      // continuous + explicit Stop.
      rec.continuous = !isAppleTouchDevice();
      rec.maxAlternatives = 1;
      finalTranscriptRef.current = "";
      interimTranscriptRef.current = "";
      setVoiceTranscript("");
      setVoiceStopping(false);
      setVoiceFallbackOpen(false);
      recognitionRef.current = rec;

      const finish = () => {
        if (recognitionRef.current !== rec) return;
        const transcript = combinedVoiceTranscript();
        clearVoiceTimeout();
        recognitionRef.current = null;
        finalTranscriptRef.current = "";
        interimTranscriptRef.current = "";
        setVoiceTranscript("");
        setListening(false);
        setVoiceStopping(false);
        if (transcript) {
          void handleVoice(transcript);
        } else {
          openVoiceFallback(isAppleTouchDevice()
            ? "Didn't catch that on this iPad/iPhone — tap the box below, tap the 🎤 microphone on your keyboard, and dictate instead."
            : "Didn't catch that — tap Say it and try again, or type/dictate below.");
        }
      };

      rec.onresult = e => {
        if (recognitionRef.current !== rec) return;
        let interim = "";
        for (let i = e.resultIndex ?? 0; i < e.results.length; i++) {
          const result = e.results[i];
          const transcript = result?.[0]?.transcript?.trim() ?? "";
          if (!transcript) continue;
          if (result.isFinal) {
            finalTranscriptRef.current = `${finalTranscriptRef.current} ${transcript}`.trim();
          } else {
            interim = `${interim} ${transcript}`.trim();
          }
        }
        interimTranscriptRef.current = interim;
        setVoiceTranscript(combinedVoiceTranscript());
      };
      rec.onerror = e => {
        if (recognitionRef.current !== rec || e.error === "aborted") return;
        // Heard words still count, even if an error follows them.
        if (combinedVoiceTranscript()) { finish(); return; }
        if (e.error === "not-allowed" || e.error === "service-not-allowed"
            || e.error === "audio-capture" || e.error === "language-not-supported") {
          try { rec.abort(); } catch { /* already stopped */ }
          openVoiceFallback(isAppleTouchDevice()
            ? "Say it is blocked in iPad/iPhone Safari — tap the box below, tap the 🎤 microphone on your keyboard, and dictate instead."
            : "Microphone is blocked — allow it in the browser, or type/dictate below.");
          return;
        }
        // no-speech / network / other: let onend decide (it falls back).
      };
      rec.onend = finish;

      setListening(true);
      setVoiceNote(`Try ${VOICE_EXAMPLES}`);
      rec.start();
      // iPad Safari can hang listening with no result and no end.
      clearVoiceTimeout();
      voiceTimeoutRef.current = window.setTimeout(() => {
        if (recognitionRef.current !== rec) return;
        if (combinedVoiceTranscript()) {
          try { rec.stop(); } catch { finish(); }
        } else {
          try { rec.abort(); } catch { /* already stopped */ }
          openVoiceFallback();
        }
      }, 15000);
    } catch {
      openVoiceFallback();
    }
  }

  function stopVoice() {
    const rec = recognitionRef.current;
    if (!rec || voiceStopping) return;
    setVoiceStopping(true);
    setVoiceNote("Stopping…");
    try {
      // stop() asks the browser for a final result; onend then sends
      // the combined final + interim transcript through handleVoice.
      rec.stop();
    } catch {
      rec.onend?.();
    }
  }

  function cancelVoice() {
    const rec = recognitionRef.current;
    if (!rec) return;
    // Clear the active recognizer first so its abort/error/end events
    // are ignored and the transcript is definitely discarded.
    clearVoiceTimeout();
    recognitionRef.current = null;
    finalTranscriptRef.current = "";
    interimTranscriptRef.current = "";
    setVoiceTranscript("");
    setListening(false);
    setVoiceStopping(false);
    setVoiceNote("Voice cancelled.");
    try { rec.abort(); } catch { /* already stopped */ }
  }

  const voiceButton = listening ? (
    <div className="voice-listening" role="status" aria-live="polite">
      <div className="voice-listening-main">
        <MicIcon pulsing />
        <strong>{voiceStopping ? "Stopping…" : "Listening… tap Stop when done"}</strong>
      </div>
      {voiceTranscript && <p className="voice-transcript">“{voiceTranscript}”</p>}
      <div className="voice-controls">
        <button type="button" className="primary" disabled={voiceStopping} onClick={stopVoice}>
          ■ Stop
        </button>
        <button type="button" onClick={cancelVoice}>Cancel</button>
      </div>
    </div>
  ) : (
    <>
      <button type="button" className="primary big-btn voice-btn" disabled={extracting} onClick={startVoice}>
        <MicIcon /> Say it
      </button>
      {voiceFallbackOpen && (
        <div className="voice-fallback">
          <label>🎤 Dictate or type it
            <input value={voiceFallbackText} autoFocus
              placeholder='"Dentist tomorrow 3pm" · "Add milk"'
              aria-label="Dictate or type your command"
              onChange={e => setVoiceFallbackText(e.target.value)}
              onKeyDown={e => { if (e.key === "Enter") submitVoiceFallback(); }} />
          </label>
          <p className="note">On iPad/iPhone: tap the box, then the 🎤 microphone on the keyboard, and speak.</p>
          <div className="voice-controls">
            <button type="button" className="primary" disabled={!voiceFallbackText.trim() || extracting}
              onClick={submitVoiceFallback}>Add</button>
            <button type="button" onClick={() => { setVoiceFallbackOpen(false); setVoiceFallbackText(""); }}>
              Cancel
            </button>
          </div>
        </div>
      )}
    </>
  );

  const renderItemEditForm = (item: BoardItem) => (
    <div className="form item-edit-form">
      <label>Title<input value={itemEdit.title} maxLength={512}
        onChange={e => setItemEdit({ ...itemEdit, title: e.target.value })}
        placeholder="e.g. Milk × 2" /></label>
      <div className="row">
        <label>Date{itemEdit.category === "shopping" ? " (optional)" : ""}
          <input type="date" value={itemEdit.date}
            onChange={e => setItemEdit({ ...itemEdit, date: e.target.value })} /></label>
        <label>Time<input value={itemEdit.time}
          onChange={e => setItemEdit({ ...itemEdit, time: e.target.value })}
          placeholder="12:15pm" /></label>
      </div>
      <div className="row">
        <label>For whom
          <select value={itemEdit.person}
            onChange={e => setItemEdit({ ...itemEdit, person: e.target.value })}>
            {PEOPLE.map(person => <option key={person}>{person}</option>)}
          </select>
        </label>
        <label>Category
          <select value={itemEdit.category}
            onChange={e => setItemEdit({ ...itemEdit, category: e.target.value as Category })}>
            {CATEGORIES.map(c => <option key={c}>{c}</option>)}
          </select>
        </label>
      </div>
      <div>
        <span className="field-label">{item.category === "shopping" ? "Who buys (tap one or more)" : "Assign to (tap one or more)"}</span>
        <AssigneeChips people={PEOPLE} value={itemEdit.assignedTo} photos={memberPhotos}
          ariaLabel="Assign to"
          onChange={next => setItemEdit({ ...itemEdit, assignedTo: next })} />
      </div>
      <label>Action needed<input value={itemEdit.actionNeeded}
        onChange={e => setItemEdit({ ...itemEdit, actionNeeded: e.target.value })}
        placeholder="e.g. Pick up early" /></label>
      <label>Location<input value={itemEdit.location}
        onChange={e => setItemEdit({ ...itemEdit, location: e.target.value })}
        placeholder="Venue or address — tap opens Google Maps" /></label>
      <div className="row">
        <label>Amount<input value={itemEdit.amount}
          onChange={e => setItemEdit({ ...itemEdit, amount: e.target.value })}
          placeholder="$" /></label>
        <label>Hosts<input value={itemEdit.hosts}
          onChange={e => setItemEdit({ ...itemEdit, hosts: e.target.value })}
          placeholder="Host names" /></label>
      </div>
      {itemEditError && <p className="error" role="alert">{itemEditError}</p>}
      <div className="row">
        <button type="button" className="primary" disabled={itemEditBusy}
          onClick={() => void saveEditItem(item)}>
          {itemEditBusy ? "Saving…" : "Save changes"}
        </button>
        <button type="button" disabled={itemEditBusy} onClick={cancelEditItem}>Cancel</button>
      </div>
      <button type="button" className="wide" disabled={itemEditBusy}
        onClick={() => { cancelEditItem(); void toggleDone(item); }}>
        {item.done ? "Mark not done"
          : item.category === "bill" ? "Mark paid ✓" : "Mark done ✓"}
      </button>
      <p className="note">Paid or finished? Mark it {item.category === "bill" ? "paid" : "done"} and reminders stop.</p>
    </div>
  );

  // Per-member Google connections: who is connected (account,
  // sources, own last sync) with disconnect for that member only.
  const googleConnectionsList = googleConnections.length > 0 && (
    <div className="google-connections">
      {googleConnections.map(conn => (
        <div key={conn.id} className="google-connection-row">
          <div>
            <strong>✓ {conn.memberName}</strong>
            <span className="meta">
              {conn.googleAccount ? `${conn.googleAccount} · ` : ""}
              {conn.sources.map(src => src === "gmail" ? "✉️ Gmail" : "📅 Calendar").join(" + ")}
              {conn.lastSyncAtMillis ? ` · Last sync ${new Date(conn.lastSyncAtMillis).toLocaleString([], { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" })}` : ""}
            </span>
          </div>
          {connectMemberName !== "" && conn.memberName === connectMemberName && (
            <button type="button" className="link danger-link"
              disabled={googleDisconnectBusy}
              onClick={() => void handleDisconnectGoogle(conn)}>
              Disconnect
            </button>
          )}
        </div>
      ))}
      <p className="note">Each member connects their own Google account from their own phone — nobody can connect someone else's. Synced items show on the board to everyone. Sync reads all connected accounts hourly; duplicates land once.</p>
    </div>
  );
  // Who is connecting + source ticks + Connect/Reconnect for them.
  const googleConnectPicker = (
    <>
      {members.length > 0 && (
        <label>This phone is
          <select value={connectMemberName}
            onChange={e => setMyMember(e.target.value)}>
            <option value="">Select your name</option>
            {members.map(m => (
              <option key={m} value={m}>{m}</option>
            ))}
          </select>
        </label>
      )}
      {!connectMemberName && members.length > 0 && (
        <p className="note">Select your name first — this phone will only connect, reconnect, or disconnect your own account.</p>
      )}
      {connectMemberName && (
        <p className="note">You are connecting <strong>your own</strong> account as {connectMemberName}. Other members connect theirs from their own phones.</p>
      )}
      <label className="source-toggle">
        <input type="checkbox" checked={syncGmail} onChange={e => setSyncGmail(e.target.checked)} />
        ✉️ Gmail — school notices, bills, coupons, RSVPs
      </label>
      <label className="source-toggle">
        <input type="checkbox" checked={syncCalendar} onChange={e => setSyncCalendar(e.target.checked)} />
        📅 Google Calendar — upcoming events
      </label>
      {googleSources.length === 0 && (
        <p className="error" role="alert">Pick at least one — Gmail, Calendar, or both.</p>
      )}
      <button type="button" className="primary wide"
        disabled={googleSources.length === 0 || !connectMemberName}
        onClick={() => setShowGoogleWarningHelp(true)}>
        {!connectMemberName
          ? "Select your name first"
          : connectMemberConnection
            ? "Reconnect my account / change sources"
            : `Connect my ${googleSourcesLabel || "Gmail & Calendar"}`}
      </button>
      <p className="note">Google will ask which account — pick your own account. Read-only.</p>
      {showGoogleWarningHelp && (
        <div className="crop-overlay" role="dialog" aria-modal="true"
          aria-label="Before you continue to Google">
          <div className="crop-card google-warning-card">
            <h3>Before you continue to Google</h3>
            <p>Google may show <strong>“Google hasn’t verified this app”</strong>. There is no Continue button on that screen.</p>
            <ol className="google-warning-steps">
              <li>Tap <strong>Advanced</strong> if Google shows it.</li>
              <li>Tap the underlined <strong>“Go to … (unsafe)”</strong> link in the red box — <strong>that link is Continue</strong>.</li>
              <li>Do <strong>not</strong> tap <strong>Back to safety</strong>.</li>
            </ol>
            <p className="note">Then pick your own Google account. Read-only Gmail/Calendar.</p>
            <button type="button" className="primary wide" disabled={googleConnectBusy}
              onClick={() => {
                setGoogleConnectBusy(true);
                void googleConnectUrl(familyId, googleSources, connectMemberName)
                  .then(url => { window.location.href = url; })
                  .catch(() => {
                    setGoogleConnectBusy(false);
                    setShowGoogleWarningHelp(false);
                    setGoogleSyncError(
                      "Couldn't start Google connect — try again in a minute.");
                  });
              }}>
              {googleConnectBusy ? "Opening Google…" : "Continue to Google"}
            </button>
            <button type="button" className="wide" disabled={googleConnectBusy}
              onClick={() => setShowGoogleWarningHelp(false)}>
              Cancel
            </button>
          </div>
        </div>
      )}
    </>
  );

  const draftForm = (
    <div className="form">
      {draft.imageUrl && <img className="preview" src={draft.imageUrl} alt="Uploaded notice" />}
      <label>Title<input value={draft.title} onChange={e => setDraft({ ...draft, title: e.target.value })} placeholder="e.g. Half-day dismissal" /></label>
      <label>Date<input type="date" value={draft.date} onChange={e => setDraft({ ...draft, date: e.target.value })} /></label>
      <label>Time<input value={draft.time} onChange={e => setDraft({ ...draft, time: e.target.value })} placeholder="12:15pm" /></label>
      <details className="form-details">
        <summary>More details (optional)</summary>
        <div className="form form-details-body">
          <div className="row">
            <label>For whom
              <select value={draft.person} onChange={e => setDraft({ ...draft, person: e.target.value as Person })}>
                {PEOPLE.map(p => <option key={p}>{p}</option>)}
              </select>
            </label>
            <label>Category
              <select value={draft.category} onChange={e => setDraft({ ...draft, category: e.target.value as Category })}>
                {CATEGORIES.map(c => <option key={c}>{c}</option>)}
              </select>
            </label>
          </div>
          <label>Amount<input value={draft.amount} onChange={e => setDraft({ ...draft, amount: e.target.value })} placeholder="$" /></label>
          <div>
            <span className="field-label">{draft.category === "shopping" ? "Who buys (tap one or more)" : "Assign to (tap one or more)"}</span>
            <AssigneeChips people={PEOPLE} value={draft.assignedTo} photos={memberPhotos}
              ariaLabel="Assign to"
              onChange={next => setDraft({ ...draft, assignedTo: next })} />
          </div>
          <label>Action needed<input value={draft.actionNeeded} onChange={e => setDraft({ ...draft, actionNeeded: e.target.value })} placeholder="e.g. Pick up early" /></label>
          <label>Location<input value={draft.location} onChange={e => setDraft({ ...draft, location: e.target.value })} placeholder="Venue or address — tap opens Google Maps" /></label>
          <LocationLink location={draft.location} className="meta" />
          <label>Hosts<input value={draft.hosts} onChange={e => setDraft({ ...draft, hosts: e.target.value })} placeholder="e.g. Host One and Host Two" /></label>
        </div>
      </details>
    </div>
  );

  if (!familyId) {
    return (
      <main className="app">
        <header className="topbar">
          <div>
            <h1>SnapNudge</h1>
            <p className="subtitle">Snap a notice, get a gentle nudge — one shared family board.</p>
          </div>
        </header>
        <InstallBanner />
        <details className="collapse-card">
          <summary>✨ What SnapNudge does</summary>
          <HowItWorks />
        </details>
        <section className="start-card start-auth">
          <div className="start-tabs" role="tablist" aria-label="Create or log in">
            <button type="button" role="tab" aria-selected={startTab === "create"}
              className={startTab === "create" ? "active" : ""} disabled={startBusy}
              onClick={() => setStartTab("create")}>Create board</button>
            <button type="button" role="tab" aria-selected={startTab === "login"}
              className={startTab === "login" ? "active" : ""} disabled={startBusy}
              onClick={() => setStartTab("login")}>Log in</button>
          </div>
          {startTab === "create" ? (
            <>
              <label>Family name
                <input value={startName} onChange={e => setStartName(e.target.value)}
                  placeholder="e.g. Example Family" disabled={startBusy} />
              </label>
              <p className="note start-note">Family members — items get sorted by person.</p>
              {startMembers.map((member, i) => (
                <div className="row member-row" key={i}>
                  <input value={member} maxLength={40} disabled={startBusy}
                    placeholder={i === 0 ? "Your name" : "Family member name"}
                    aria-label={`Family member ${i + 1}`}
                    onChange={e => setStartMembers(prev =>
                      prev.map((m, j) => (j === i ? e.target.value : m)))} />
                  {startMembers.length > 1 && (
                    <button type="button" className="member-remove" disabled={startBusy}
                      aria-label={`Remove member ${i + 1}`}
                      onClick={() => setStartMembers(prev => prev.filter((_, j) => j !== i))}>
                      Remove
                    </button>
                  )}
                </div>
              ))}
              {startMembers.length < 12 && (
                <button type="button" className="link" disabled={startBusy}
                  onClick={() => setStartMembers(prev => [...prev, ""])}>
                  + Add member
                </button>
              )}
              <label>Recovery email <span className="note">(optional, for a forgotten code)</span>
                <input type="email" value={startEmail} onChange={e => setStartEmail(e.target.value)}
                  placeholder="you@example.com" disabled={startBusy} autoComplete="email" />
              </label>
              <button className="primary wide" disabled={startBusy} onClick={() => void handleCreateFamily()}>
                {startBusy ? "Waking up the board…" : "Create family board"}
              </button>
            </>
          ) : (
            <>
              <p className="note start-note">Use your family code — the same code you invite family with.</p>
              <label>Invite code
                <input value={startCode} onChange={e => setStartCode(e.target.value.toUpperCase())}
                  placeholder="e.g. AB12CD34" disabled={startBusy} autoCapitalize="characters" />
              </label>
              <button className="primary wide" disabled={startBusy} onClick={() => void handleJoinFamily()}>
                {startBusy ? "Waking up the board…" : "Log in with code"}
              </button>
            </>
          )}
          {startBusy && <p className="note">First connection can take up to a minute while the board wakes up.</p>}
          {startError && <p className="error" role="alert">{startError}</p>}
        </section>
        <details className="collapse-card">
          <summary>Forgot your code?</summary>
          <p className="note">Enter the recovery email from when the board was created and we'll email the code to it.</p>
          <label>Recovery email
            <input type="email" value={recoverEmail} onChange={e => setRecoverEmail(e.target.value)}
              placeholder="you@example.com" disabled={recoverBusy} autoComplete="email" />
          </label>
          <button className="wide" disabled={recoverBusy} onClick={() => void handleRecoverCode()}>
            {recoverBusy ? "Waking up the board…" : "Email me my code"}
          </button>
          {recoverMessage && <p className="note" role="status">{recoverMessage}</p>}
        </details>
        <PrivacyTermsCard id="privacy-terms" />
        {toast && (
          <div className="toast" role="status">
            {toast}
            {undoItemIds.length > 0 && <button className="toast-undo" onClick={() => void undoAutoSave()}>Undo</button>}
          {undoDoneItem && <button className="toast-undo" onClick={() => { const it = undoDoneItem; setUndoDoneItem(null); setToast(""); void toggleDone(it, true); }}>Undo</button>}
          </div>
        )}
      </main>
    );
  }

  return (
    <main className="app">
      <header className="topbar">
        <div>
          <h1>SnapNudge</h1>
          <p className="subtitle">
            <span className={online ? "sync-dot ok" : "sync-dot"} aria-hidden="true" />
            {online === null || syncing ? "Syncing…" : online ? `Synced${familyName ? ` · ${familyName}` : ""}` : "Reconnecting…"}
            {needsOwner > 0 ? ` · ${needsOwner} need${needsOwner === 1 ? "s" : ""} an owner` : ""}
          </p>
        </div>
        <input ref={photoFileRef} type="file" accept="image/*" hidden
          onChange={e => {
            void onMemberPhoto(photoTargetRef.current, e.target.files?.[0]);
            e.target.value = "";
          }} />
      </header>
      {online === false && (
        <p className="reconnect-note" role="status">
          {syncFailures < 4
            ? "Reconnecting — board is waking up, retrying automatically."
            : "Can't reach the board — showing this phone's copy, still retrying."}
          <button className="link" onClick={() => { setSyncFailures(0); void refreshItems(familyId); }}>Refresh</button>
        </p>
      )}

      {screen === "board" && (
        <>
          <InstallBanner familyId={familyId} />
          {members.length === 0 && online === true && (
            <section className="install-banner">
              <div className="install-banner-text">
                <strong>👨‍👩‍👧‍👦 Who is this board for?</strong>
                <span>Add your family members so items sort by person.</span>
                <button type="button" className="install-banner-action"
                  onClick={() => setScreen("menu")}>Add family members</button>
              </div>
            </section>
          )}
          <section className="upload-card">
            <div className="upload-title">Add in seconds</div>
            <div className="row">
              <button className="primary big-btn" disabled={extracting} onClick={() => fileRef.current?.click()}>
                {extracting ? (photoProgress ? `Reading ${Math.min(photoProgress.done + 1, photoProgress.total)} of ${photoProgress.total}…` : "Reading…") : "📸 Snap it"}
              </button>
              {voiceButton}
            </div>
            <details className="add-more">
              <summary>More ways to add</summary>
              <p className="note example-line">Try: "Dentist tomorrow 3pm" · "Add milk"</p>
              <button className="add-pill wide" onClick={() => setScreen("add")}>✎ Type it</button>
            </details>
            <div className="add-pills">
              {/* Home prompt is per phone owner: connected owner
                  sees no big Connect button; unselected phone is
                  asked whose it is; partial owner is asked only
                  for the missing source. */}
              {!connectMemberName ? (
                <button className="add-pill wide" onClick={() => setScreen("automatic")}>👤 Select your name to connect Gmail/Calendar</button>
              ) : !connectMemberConnection ? (
                <button className="add-pill wide" onClick={() => setScreen("automatic")}>✉️ Connect my Gmail/Calendar</button>
              ) : !(connectMemberConnection.sources ?? []).includes("gmail") ? (
                <button className="add-pill wide" onClick={() => setScreen("automatic")}>✉️ Connect my Gmail</button>
              ) : !(connectMemberConnection.sources ?? []).includes("calendar") ? (
                <button className="add-pill wide" onClick={() => setScreen("automatic")}>📅 Connect my Calendar</button>
              ) : null}
            </div>
            {googleConnected && (
              <p className="note google-home-note">✓ {googleConnections.length > 0
                ? googleConnections.map(c => c.memberName).join(", ")
                : connectedLabel || "Gmail/Calendar"} connected — syncs hourly and notifies you, even when the app is closed</p>
            )}
            {voiceNote && <p className="note" role="status">{voiceNote}</p>}
            <input ref={fileRef} type="file" accept="image/*" multiple hidden onChange={e => void onPhotos(e.target.files)} />
          </section>

          {toBuyPreview.length > 0 && (
            <section className="tobuy-preview">
              <div className="tobuy-head-row">
                <span className="tobuy-title-group">
                  <span className="tobuy-head">🛒 To buy ({toBuyPreview.length})</span>
                  <button className="tobuy-arrow" aria-expanded={toBuyOpen}
                    aria-label={toBuyOpen ? "Collapse To buy" : "Expand To buy"}
                    onClick={() => setToBuyOpen(o => !o)}>
                    <span aria-hidden="true">{toBuyOpen ? "▾" : "▸"}</span>
                  </button>
                </span>
                <button className="tobuy-open" onClick={() => setScreen("shopping")}>Shopping ›</button>
              </div>
              {toBuyOpen && toBuyPreview.slice(0, 3).map(item => (
                <span key={item.id} className="tobuy-line">
                  <span className="tobuy-name">{item.title}</span>
                  <span className="tobuy-buyer">{assigneeLabel(item.assignedTo)}</span>
                  <button type="button" className="edit-btn"
                    aria-label={`Edit ${item.title}`} title="Edit"
                    onClick={() => { startEditItem(item); setExpandedShopId(item.id); setScreen("shopping"); }}>✎</button>
                  <button type="button" className="shop-icon tick-icon"
                    aria-label={`Mark ${item.title} bought`}
                    title="Mark bought"
                    onClick={() => void toggleDone(item, true)}>✓</button>
                </span>
              ))}
              {toBuyOpen && toBuyPreview.length > 3 && <span className="tobuy-more">+{toBuyPreview.length - 3} more</span>}
            </section>
          )}

          <nav className="chips person-row" aria-label="Filter by person">
            {/* No Everyone chip: All covers it. Everyone stays an owner/badge/dropdown value. */}
            {(["All", ...PEOPLE.filter(p => p !== "Everyone")] as const).map(p => {
              const active = filter === p;
              return (
                <button key={p} className={active ? "chip person-chip active" : "chip person-chip"}
                  onClick={() => setFilter(p)}>
                  {p !== "All" && <PersonAvatar name={p} small photo={memberPhotos[p]} />}
                  {p}{p !== "All" ? ` (${items.filter(i => i.category !== "shopping" && !i.done && (i.person === p || isAssignedTo(i, p))).length})` : ""}
                </button>
              );
            })}
          </nav>

          <section className="routines-preview">
            <div className="tobuy-head-row">
              <button className="tobuy-toggle" aria-expanded={routinesOpen}
                onClick={() => setRoutinesOpen(o => !o)}>
                🔁 Routines{routinesDueToday.length > 0
                  ? ` (${routinesDoneToday}/${routinesDueToday.length} done today)`
                  : visibleRoutines.length > 0 ? ` (${visibleRoutines.length})` : ""}
                {" "}<span aria-hidden="true">{routinesOpen ? "▾" : "▸"}</span>
              </button>
              {!routinesOpen && routinesDueToday.length > routinesDoneToday && (
                <span className="tobuy-more">
                  {routinesDueToday.length - routinesDoneToday} to tick
                </span>
              )}
            </div>
            {routinesOpen && (
              <>
                {visibleRoutines.length === 0 && (
                  <p className="note routine-empty">
                    Medicine, vitamins, pregnancy care, kids' habits —
                    add one below and tick it each day.
                  </p>
                )}
                {visibleRoutines.map(routine => {
                  const due = routineDueOn(routine, todayStr);
                  const doneToday = routine.lastDoneDate === todayStr;
                  const streak = routineStreak(routine, todayStr);
                  return (
                    <div key={routine.id}
                      className={due ? "routine-row" : "routine-row not-due"}>
                      <button className={doneToday ? "shop-check checked" : "shop-check"}
                        disabled={!due}
                        aria-pressed={doneToday}
                        aria-label={due
                          ? `${doneToday ? "Untick" : "Tick"} ${routine.title} for today`
                          : `${routine.title} is not due today`}
                        onClick={() => void handleTickRoutine(routine)}>
                        {doneToday ? "☑" : "☐"}
                      </button>
                      <div className="routine-main">
                        <span className={doneToday ? "routine-name done" : "routine-name"}>
                          {routine.title}
                        </span>
                        <span className="routine-sub">
                          <PersonAvatar name={routine.person} small
                            photo={memberPhotos[routine.person]} />
                          {routine.person} · {routineKindLabel(routine.kind)}
                          {" · "}{routine.schedule === "daily" ? "Daily"
                            : routine.daysOfWeek.map(d => DAY_LABELS[d - 1]).join(", ")}
                          {routine.time ? ` · ${prettyTime(routine.time)}` : ""}
                          {routine.reminder && routine.time ? " 🔔" : ""}
                          {streak > 1 ? ` · 🔥 ${streak} in a row` : ""}
                          {!due ? " · not today" : ""}
                        </span>
                      </div>
                      <button type="button" className="edit-btn" aria-label={`Edit routine ${routine.title}`}
                        onClick={() => startEditRoutine(routine)}>✎</button>
                      <button className="shop-icon danger-icon"
                        aria-label={`Delete routine ${routine.title}`}
                        onClick={() => void handleDeleteRoutine(routine)}>🗑</button>
                    </div>
                  );
                })}
                <div className="routine-add">
                  <strong>{editingRoutineId ? "✎ Edit routine" : "Add a routine"}</strong>
                  <div className="chips compact routine-templates" role="group"
                    aria-label="Routine templates">
                    {ROUTINE_KINDS.map(t => (
                      <button key={t.kind} type="button"
                        aria-pressed={routineKind === t.kind}
                        className={routineKind === t.kind ? "chip active" : "chip"}
                        onClick={() => {
                          setRoutineKind(t.kind);
                          if (!routineTitle.trim()) setRoutineTitle(t.example);
                        }}>{t.label}</button>
                    ))}
                  </div>
                  <input value={routineTitle} maxLength={80}
                    placeholder="e.g. Take medicine, Prenatal vitamin, Brush teeth"
                    aria-label="Routine name"
                    onChange={e => setRoutineTitle(e.target.value)} />
                  <div className="row routine-form-row">
                    <label>Who
                      <select value={routinePerson}
                        onChange={e => setRoutinePerson(e.target.value)}>
                        {PEOPLE.map(person => (
                          <option key={person} value={person}>{person}</option>
                        ))}
                      </select>
                    </label>
                    <label>Time
                      <input type="time" value={routineTime}
                        onChange={e => setRoutineTime(e.target.value)} />
                    </label>
                  </div>
                  <div className="chips compact" role="group" aria-label="How often">
                    {(["daily", "weekly"] as const).map(schedule => (
                      <button key={schedule} type="button"
                        aria-pressed={routineSchedule === schedule}
                        className={routineSchedule === schedule ? "chip active" : "chip"}
                        onClick={() => setRoutineSchedule(schedule)}>
                        {schedule === "daily" ? "Every day" : "Weekly"}
                      </button>
                    ))}
                    <label className="routine-reminder-toggle">
                      <input type="checkbox" checked={routineReminder}
                        onChange={e => setRoutineReminder(e.target.checked)} />
                      🔔 Remind me
                    </label>
                  </div>
                  {routineSchedule === "weekly" && (
                    <div className="check-days" aria-label="Days of the week">
                      {DAY_LABELS.map((label, i) => {
                        const day = i + 1;
                        const active = routineDays.includes(day);
                        return (
                          <button key={label} type="button" aria-pressed={active}
                            className={active ? "chip active" : "chip"}
                            onClick={() => setRoutineDays(prev => active
                              ? prev.filter(d => d !== day) : [...prev, day])}>
                            {label}
                          </button>
                        );
                      })}
                    </div>
                  )}
                  <button className="primary wide" disabled={routineBusy || !routineTitle.trim()}
                    onClick={() => void handleAddRoutine()}>
                    {routineBusy ? "Saving…" : editingRoutineId ? "Save routine" : "Add routine"}
                  </button>
                  {editingRoutineId && (
                    <button className="wide" disabled={routineBusy} onClick={cancelEditRoutine}>
                      Cancel edit
                    </button>
                  )}
                  <p className="note routine-note">
                    Reminder pops up on phones with notifications on,
                    at the time you set, until ticked for the day.
                  </p>
                </div>
              </>
            )}
          </section>

          {(["Today", "This week", "Later"] as const).map(section => {
            const inSection = visible.filter(i => sectionFor(i.date) === section);
            // Later always shows (even when empty) so future events
            // beyond this week are never hidden below the fold.
            if (inSection.length === 0 && section !== "Later") return null;
            return (
              <section key={section}>
                <h2>{section}{inSection.length > 0 ? ` (${inSection.length})` : ""}</h2>
                {inSection.length === 0 && (
                  <p className="empty">Nothing later yet — events after this week will show here.</p>
                )}
                {inSection.map(item => (
                  <article key={item.id} className={item.done ? "card done" : "card"}
                    onClick={() => { setSelectedId(item.id); setScreen("item"); }}>
                    <div className="card-main">
                      <strong>{item.title}</strong>
                      <span className="meta">{item.person} · {prettyDate(item.date)}{item.time ? ` · ${item.time}` : ""}{item.amount ? ` · ${item.amount}` : ""}</span>
                      {item.hosts && <span className="meta">Hosted by {item.hosts}</span>}
                      {sourceLabel(item) && <span className="meta">{sourceLabel(item)}</span>}
                      {item.actionNeeded && <span className="meta">{item.actionNeeded}</span>}
                      <LocationLink location={item.location} className="meta" />
                      {parseAssignees(item.assignedTo).length > 0 || item.person === "Everyone"
                        ? <span className="badge assigned">
                            {parseAssignees(item.assignedTo || "Everyone").map(name => (
                              <PersonAvatar key={name} name={name} small photo={memberPhotos[name]} />
                            ))}
                            ✓ {assigneeLabel(item.assignedTo)}
                          </span>
                        : <span className="badge needs">Needs owner</span>}
                    </div>
                    <div className="card-side">
                      <button type="button" className="edit-btn"
                        aria-label={`Edit ${item.title}`} title="Edit"
                        onClick={e => {
                          e.stopPropagation();
                          startEditItem(item);
                          setSelectedId(item.id);
                          setScreen("item");
                        }}>✎</button>
                      <button type="button"
                        className={item.done ? "shop-icon tick-icon tick-done" : "shop-icon tick-icon"}
                        aria-label={item.done ? `Mark ${item.title} not done`
                          : `Mark ${item.title} ${item.category === "bill" ? "paid" : "done"}`}
                        title={item.done ? "Mark not done" : item.category === "bill" ? "Mark paid" : "Mark done"}
                        onClick={e => { e.stopPropagation(); void toggleDone(item, true); }}>✓</button>
                      <button type="button" className="shop-icon danger-icon"
                        aria-label={`Delete ${item.title}`} title="Delete"
                        onClick={e => { e.stopPropagation(); void removeItem(item, true); }}>🗑</button>
                    </div>
                  </article>
                ))}
              </section>
            );
          })}
          {visible.length === 0 && <p className="empty">{online === true ? "Nothing here. Add your first notice above." : "⏳ Waiting to sync — your items will appear here."}</p>}
        </>
      )}

      {screen === "add" && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>Add to the board</h2>
          <div className="upload-card">
            <div className="upload-title">📸 Screenshot or photo</div>
            <button className="primary big-btn" disabled={extracting} onClick={() => fileRef.current?.click()}>
              {extracting ? (photoProgress ? `Reading ${Math.min(photoProgress.done + 1, photoProgress.total)} of ${photoProgress.total}…` : "Reading your notice…") : "Upload photos"}
            </button>
            <input ref={fileRef} type="file" accept="image/*" multiple hidden onChange={e => void onPhotos(e.target.files)} />
            <p className="note">Pick one or many photos — each is read and saved. Your photos are sent to our AI service only to read the date and reminder.</p>
          </div>
          <div className="upload-card">
            <div className="upload-title voice-title"><MicIcon /> Voice command</div>
            <p>Say {VOICE_EXAMPLES} — or ask "what's due today".</p>
            {voiceButton}
            {voiceNote && <p className="note" role="status">{voiceNote}</p>}
            <p className="note">Voice uses your browser's speech recognition; the transcript is read by our AI like pasted text. On iPad/iPhone Safari, Say it falls back to keyboard dictation (🎤 on the keyboard).</p>
          </div>
          <button className="wide" onClick={() => setScreen("shopping")}>🛒 Open shopping list{shoppingOpen > 0 ? ` (${shoppingOpen} to buy)` : ""}</button>
          <label className="block">Or paste the notice text
            <textarea rows={5} value={pasteText} onChange={e => setPasteText(e.target.value)} placeholder="Paste a school notice, bill, coupon…" />
          </label>
          <button className="primary wide" disabled={!pasteText.trim() || extracting} onClick={() => void onPasteExtract()}>
            {extracting ? "Reading your notice…" : "Read it and confirm"}
          </button>
          <h3>Manual add</h3>
          {draftForm}
          <button className="primary wide" onClick={() => void saveDraft()}>Save to board</button>
        </section>
      )}

      {screen === "confirm" && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>{editingProposalIndex >= 0 ? "Edit details" : "Confirm details"}{confirmQueue.length > 0 ? ` (${confirmQueue.length + 1} to check)` : ""}</h2>
          {extracting ? (
            <p className="note" role="status">⏳ Reading your notice…</p>
          ) : draft.aiRead ? (
            <p className="note">
              ✨ AI read this notice
              {draft.confidence !== undefined
                ? ` (${Math.round(draft.confidence * 100)}% confident)` : ""}
              {" "}— not confident enough to auto-save, so check every field before saving.
            </p>
          ) : (
            <p className="note">Nothing is saved until you tap Save — check every field.</p>
          )}
          {confirmQueue.length > 0 && (
            <p className="note">Save or discard this one to see the next photo ({confirmQueue.length} more after this).</p>
          )}
          {extractNote && <p className="error" role="alert">{extractNote}</p>}
          {draft.sourceText && (
            <blockquote className="source"><span>Source</span>{draft.sourceText}</blockquote>
          )}
          {draftForm}
          <button className="primary wide" disabled={extracting} onClick={() => void saveConfirmDraft()}>
            {extracting ? "Reading your notice…" : confirmQueue.length > 0 ? "Save & next photo" : "Save to board"}
          </button>
          <button className="wide" onClick={discardConfirmDraft}>{editingProposalIndex >= 0 ? "Cancel edit" : confirmQueue.length > 0 ? "Discard & next photo" : "Discard"}</button>
        </section>
      )}

      {screen === "item" && selected && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>{selected.title}</h2>
          <p className="meta big">{selected.person} · {selected.category} · {prettyDate(selected.date)}{selected.time ? ` · ${selected.time}` : ""}</p>
          {selected.hosts && <p className="meta big">Hosted by {selected.hosts}</p>}
          {sourceLabel(selected) && <p className="meta big">{sourceLabel(selected)}</p>}
          {selected.location?.trim() && (
            <p className="meta big"><LocationLink location={selected.location} /></p>
          )}
          {selected.amount && <p className="meta big">Amount: {selected.amount}</p>}
          {selected.actionNeeded && <p className="meta big">Action: {selected.actionNeeded}</p>}
          {selected.sourceText && <blockquote className="source"><span>Source</span>{selected.sourceText}</blockquote>}
          {editingItemId === selected.id ? (
            <>
              <h3>✎ Edit item</h3>
              {renderItemEditForm(selected)}
            </>
          ) : (
            <button className="wide" onClick={() => startEditItem(selected)}>✎ Edit item</button>
          )}
          {editingItemId !== selected.id && (
            <>
              <h3>Assign to (tap one or more)</h3>
              <AssigneeChips people={PEOPLE} value={selected.assignedTo} photos={memberPhotos}
                ariaLabel="Assign to"
                onChange={next => void assignOwner(selected, next)} />
              <p className="note">{selected.category === "shopping" && !selected.date
                  ? "Shopping item — no date, so no reminders. It stays on the shopping list until checked off."
                  : "Reminders: day before + 30 minutes before (no time set: morning of)."}</p>
              <button className="wide" onClick={() => void toggleDone(selected)}>
                {selected.done ? "Mark not done" : selected.category === "bill" ? "Mark paid ✓" : "Mark done ✓"}
              </button>
              <button className="danger wide" onClick={() => void removeItem(selected)}>
                Delete
              </button>
            </>
          )}
        </section>
      )}


      {screen === "shopping" && (
        <section>
          <h2 className="shop-heading">🛒 Shopping</h2>
          <h3>To buy ({shoppingOpen})</h3>
          <p className="note shop-hint">Tap ✓ when bought — it moves to Bought below.</p>
          <div className="shop-list">
          {shoppingItems.filter(i => !i.done).map(item => {
            const expanded = expandedShopId === item.id;
            return (
            <article key={item.id} className="shop-row">
              <div className="shop-line">
                <button className="shop-main" aria-expanded={expanded}
                  onClick={() => setExpandedShopId(expanded ? "" : item.id)}>
                  <span className="shop-name">{item.title}</span>
                  <span className="shop-sub">
                    {item.date ? `🗓 ${prettyDate(item.date)}${item.time ? ` ${item.time}` : ""} · ` : ""}
                    {assigneeLabel(item.assignedTo)}
                    {item.amount ? ` · ${item.amount}` : ""}
                    {item.location ? ` · 📍 ${item.location}` : ""}
                  </span>
                </button>
                <button type="button" className="edit-btn" aria-label={`Edit ${item.title}`}
                  title="Edit item"
                  onClick={() => {
                    startEditItem(item);
                    setExpandedShopId(item.id);
                  }}>✎</button>
                <button type="button" className="shop-icon tick-icon"
                  aria-label={`Mark ${item.title} bought`}
                  title="Mark bought"
                  onClick={() => void toggleDone(item, true)}>✓</button>
                <button className="shop-icon danger-icon" aria-label={`Delete ${item.title}`}
                  onClick={() => void removeItem(item, true)}>🗑</button>
              </div>
              {expanded && (
                <div className="shop-expand">
                  {editingItemId === item.id ? (
                    <>
                      <strong>✎ Edit item</strong>
                      {renderItemEditForm(item)}
                    </>
                  ) : (
                    <button type="button" className="wide" onClick={() => startEditItem(item)}>
                      ✎ Edit item
                    </button>
                  )}
                  {editingItemId !== item.id && (<>
                  <span className="field-label">Who buys</span>
                  <AssigneeChips people={PEOPLE} value={item.assignedTo} photos={memberPhotos}
                    ariaLabel={`Buyer for ${item.title}`}
                    onChange={next => void assignOwner(item, next)} />
                  </>)}
                  {item.actionNeeded && item.actionNeeded !== "Buy" && <p className="tiny-note">{item.actionNeeded}</p>}
                  <LocationLink location={item.location} className="meta" />
                </div>
              )}
            </article>
            );
          })}
          </div>
          {shoppingOpen === 0 && <p className="empty">Nothing to buy ✓ Add what finished below.</p>}

          <div className="upload-card shop-card">
            <div className="upload-title">Finished at home? Tap to add</div>
            <div className="chips compact shop-chips">
              {frequentChips.map(name => (
                <button key={name} className="chip" onClick={() => void quickAddShopping(name)}>
                  + {name}
                </button>
              ))}
            </div>
            <div className="row">
              <input value={shopName} onChange={e => setShopName(e.target.value)}
                placeholder="Item, e.g. Milk" aria-label="Shopping item"
                onKeyDown={e => { if (e.key === "Enter") void addShoppingItem(); }} />
              <input value={shopQty} onChange={e => setShopQty(e.target.value)}
                placeholder="Qty" aria-label="Quantity" style={{ maxWidth: 80 }} />
            </div>
            <div className="shop-add-row">
              <span className="field-label">Who buys</span>
              <AssigneeChips people={PEOPLE} value={shopBuyer} photos={memberPhotos}
                ariaLabel="Who buys" onChange={setShopBuyer} />
              <button className="primary wide" onClick={() => void addShoppingItem()}>Add to list</button>
            </div>
            <div className="row">
              <button disabled={extracting} onClick={() => shopFileRef.current?.click()}>
                {extracting ? "Reading…" : "📸 Snap empty item"}
              </button>
              {voiceButton}
            </div>
            <input ref={shopFileRef} type="file" accept="image/*" multiple hidden
              onChange={e => void onPhotos(e.target.files, "shopping")} />
            {voiceNote && <p className="note" role="status">{voiceNote}</p>}
          </div>

          <div className="connect-card shop-remind">
            <button className="shop-remind-toggle" aria-expanded={checkOpen}
              onClick={() => setCheckOpen(o => !o)}>
              <span>🔔 Check what's finished — {checkDays.length ? `${checkDaysLabel} ${checkTimeLabel}` : "pick days"}</span>
              <span aria-hidden="true">{checkOpen ? "▴" : "▾"}</span>
            </button>
            {checkOpen && (<>
            <div className="check-days" aria-label="Reminder days">
              {CHECK_DAYS.map(([day, label]) => (
                <button key={label} aria-pressed={checkDays.includes(day)}
                  className={checkDays.includes(day) ? "chip active" : "chip"}
                  onClick={() => toggleCheckDay(day)}>{label}</button>
              ))}
            </div>
            <div className="check-times" aria-label="Reminder time">
              {CHECK_TIMES.map(([time, label]) => (
                <button key={time} aria-pressed={checkTime === time}
                  className={checkTime === time ? "chip active" : "chip"}
                  onClick={() => setCheckTime(time)}>{label}</button>
              ))}
            </div>
            <button className="primary" disabled={checkDays.length === 0}
              onClick={() => void addWeeklyCheck()}>
              {checkDays.length === 0
                ? "Pick at least one day"
                : `Remind me — ${checkDaysLabel} ${checkTimeLabel}`}
            </button>
            </>)}
          </div>

          {shoppingBought.length > 0 && (
            <div className="bought-head">
              <button className="bought-toggle" aria-expanded={boughtOpen}
                onClick={() => setBoughtOpen(o => !o)}>
                Bought ({shoppingBought.length}) {boughtOpen ? "▾" : "▸"}
              </button>
              <button className="clear-bought" disabled={clearingBought}
                onClick={() => void clearBought()}>
                {clearingBought ? "Clearing…" : "Clear bought"}
              </button>
            </div>
          )}
          {shoppingBought.length > 0 && (
            <p className="note bought-note">Bought items auto-delete after 1 day.</p>
          )}
          {boughtOpen && (
          <div className="shop-list">
          {shoppingBought.map(item => (
            <article key={item.id} className="shop-row bought">
              <div className="shop-line">
                <button className="shop-check checked"
                  aria-label={`Mark ${item.title} not bought`}
                  title="Tap to move back to To buy"
                  onClick={() => void toggleDone(item, true)}>☑</button>
                <div className="shop-main static">
                  <span className="shop-name">{item.title}</span>
                  <span className="shop-sub">{item.assignedTo ? assigneeLabel(item.assignedTo) : ""}</span>
                </div>
                <button type="button" className="edit-btn" aria-label={`Edit ${item.title}`}
                  title="Edit item"
                  onClick={() => startEditItem(item)}>✎</button>
                <button className="shop-icon danger-icon" aria-label={`Delete ${item.title}`}
                  onClick={() => void removeItem(item, true)}>🗑</button>
              </div>
              {editingItemId === item.id && (
                <div className="shop-expand">
                  <strong>✎ Edit item</strong>
                  {renderItemEditForm(item)}
                </div>
              )}
            </article>
          ))}
          </div>
          )}
        </section>
      )}

      {screen === "automatic" && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>Automatic sync</h2>
          <p className="note"><strong>Each family member connects their own Google account once</strong> — after that SnapNudge <strong>syncs everyone's hourly on its own and sends a notification when something new lands, even when the app is closed</strong> (it also checks when you open the app). Pick <strong>who is connecting</strong>, then <strong>Gmail only, Calendar only, or both</strong> — read-only, Google only asks for what you tick. Items with a title and date <strong>auto-save to the board</strong> (the same item from two members' accounts lands once); anything missing a title or date waits below for Add or Dismiss on a manual Sync now. Each member can disconnect only their own in Settings.</p>
          <div className="connect-card">
            <div><strong>✉️ Gmail + 📅 Google Calendar</strong><p>Recent school notices, bills, coupons and RSVPs from Gmail, and upcoming calendar events, land on the board below — from every connected member's account.</p></div>
            {googleConnectionsList}
            {googleConnectPicker}
            {googleConnected && (
              <button className="wide" disabled={googleSyncing} onClick={() => void handleGoogleSync()}>
                {googleSyncing ? "Reading everyone's Gmail/Calendar…" : "Sync now (everyone)"}
              </button>
            )}
          </div>
          {googleSyncError && <p className="error" role="alert">{googleSyncError}</p>}
          {googleSyncedOnce && proposals.length === 0 && syncAdded.length === 0 && !googleSyncing && (
            <p className="empty">Nothing new — you're all caught up ✓</p>
          )}
          {syncSkippedDuplicates > 0 && !googleSyncing && (
            <p className="note">{syncSkippedDuplicates} duplicate{syncSkippedDuplicates === 1 ? "" : "s"} already on the board — skipped.</p>
          )}
          {syncAdded.length > 0 && <h3>Added ✓</h3>}
          {syncAdded.map(entry => (
            <article key={entry.item.id} className="card proposal-card">
              <div className="card-main">
                <strong>{entry.item.title}</strong>
                <span className="meta">
                  {entry.memberName ? `From ${entry.memberName} · ` : ""}{entry.source === "gmail" ? "✉️ Gmail" : "📅 Calendar"} · {entry.item.person} · {entry.item.category}
                  {` · ${prettyDate(entry.item.date)}`}{entry.item.time ? ` · ${entry.item.time}` : ""}
                  {entry.item.amount ? ` · ${entry.item.amount}` : ""}
                </span>
                {entry.item.hosts && <span className="meta">Hosted by {entry.item.hosts}</span>}
                {entry.item.actionNeeded && <span className="meta">{entry.item.actionNeeded}</span>}
                <LocationLink location={entry.item.location} className="meta" />
              </div>
              <div className="proposal-actions">
                <button type="button" className="edit-btn" onClick={() => {
                  startEditItem(entry.item);
                  setSelectedId(entry.item.id);
                  setScreen("item");
                }}>✎</button>
                <button onClick={() => void undoSyncAdded(entry)}>Undo</button>
              </div>
            </article>
          ))}
          {proposals.length > 0 && <h3>Needs a check</h3>}
          {proposals.map((proposal, index) => (
            <article key={`${proposal.source}-${index}`} className="card proposal-card">
              <div className="card-main">
                <strong>{proposal.title || "Untitled item"}</strong>
                <span className="meta">
                  {proposal.memberName ? `From ${proposal.memberName} · ` : ""}{proposal.source === "gmail" ? "✉️ Gmail" : "📅 Calendar"} · {proposal.person || "Everyone"} · {proposal.category}
                  {proposal.date ? ` · ${prettyDate(proposal.date)}` : ""}{proposal.time ? ` · ${proposal.time}` : ""}
                  {proposal.amount ? ` · ${proposal.amount}` : ""}
                </span>
                {proposal.hosts && <span className="meta">Hosted by {proposal.hosts}</span>}
                {proposal.actionNeeded && <span className="meta">{proposal.actionNeeded}</span>}
                <LocationLink location={proposal.location} className="meta" />
                {proposal.sourceText && <span className="meta">“{proposal.sourceText}”</span>}
              </div>
              <div className="proposal-actions">
                <button type="button" className="edit-btn" onClick={() => editProposal(proposal, index)}>✎</button>
                <button className="primary" onClick={() => void addProposal(proposal, index)}>Add</button>
                <button onClick={() => setProposals(prev => prev.filter((_, i) => i !== index))}>Dismiss</button>
              </div>
            </article>
          ))}
          <p className="note">Privacy: read-only access, only for what you tick ({syncGmail ? "gmail.readonly" : ""}{syncGmail && syncCalendar ? " + " : ""}{syncCalendar ? "calendar.readonly" : ""}{googleSources.length === 0 ? "nothing ticked yet" : ""}). {syncGmail ? "We read the last 30 days of school, bill, coupon, order, and reminder mail " : ""}{syncGmail && syncCalendar ? "and " : ""}{syncCalendar ? "all upcoming events in the next year " : ""}only to find dates and reminders. Confident items (title + date) auto-save to the board with Undo and duplicates are skipped; mail/events themselves are not stored. To add a source later, tick it and reconnect.</p>
          <details><summary>How it works</summary>
<p>Tick Gmail, Calendar, or both and connect once with Google. After that, SnapNudge syncs hourly on the server — new items land on the board with a phone notification even when nobody opens the app — and opening the app also auto-syncs silently (at most once every 30 minutes). Sync now above is just for checking right away. Items with a title and date auto-save (duplicates skipped); anything missing a title or date waits for Add or Dismiss. To stop, disconnect in Settings.</p>
          </details>
        </section>
      )}

      {screen === "menu" && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>Menu</h2>
          <details className="how-details">
            <summary>How SnapNudge works</summary>
            <HowItWorks />
          </details>
          <details className="collapse-card"><summary>🏠 Family board photo</summary>
          <label>Board name
            <input value={familyNameEdit} maxLength={80} disabled={familyNameBusy}
              placeholder="e.g. Example Family"
              onChange={e => setFamilyNameEdit(e.target.value)} />
          </label>
          <button type="button" className="primary wide"
            disabled={familyNameBusy || !familyNameEdit.trim()
              || familyNameEdit.trim() === familyName}
            onClick={() => void handleSaveFamilyName()}>
            {familyNameBusy ? "Saving…" : "Save board name"}
          </button>
          <article className="card static">
            <div className="card-main"><strong>{familyName || "Family board"}</strong>
              <span className="meta">Tap the photo to add or change it — you can crop and zoom before saving.</span>
            </div>
            <span className="member-photo-actions">
              <button className="avatar-btn" disabled={photoBusy === FAMILY_PHOTO_KEY}
                aria-label={memberPhotos[FAMILY_PHOTO_KEY] ? "Change family board photo" : "Add family board photo"}
                onClick={() => { photoTargetRef.current = FAMILY_PHOTO_KEY; photoFileRef.current?.click(); }}>
                {memberPhotos[FAMILY_PHOTO_KEY]
                  ? <img className="avatar" src={memberPhotos[FAMILY_PHOTO_KEY]} alt="" aria-hidden="true" />
                  : <span className="avatar family-photo-placeholder" aria-hidden="true">🏠</span>}
                <span className="avatar-edit" aria-hidden="true">📷</span>
              </button>
              <button className="link" disabled={photoBusy === FAMILY_PHOTO_KEY}
                onClick={() => { photoTargetRef.current = FAMILY_PHOTO_KEY; photoFileRef.current?.click(); }}>
                {memberPhotos[FAMILY_PHOTO_KEY] ? "Change / crop" : "Add / crop"}
              </button>
              {memberPhotos[FAMILY_PHOTO_KEY] && (
                <button className="link avatar-remove" disabled={photoBusy === FAMILY_PHOTO_KEY}
                  onClick={() => void removeMemberPhoto(FAMILY_PHOTO_KEY)}>Remove</button>
              )}
            </span>
          </article>
          </details>
          <details className="collapse-card"><summary>👨‍👩‍👧‍👦 Board members &amp; photos</summary>
          <p className="note">Add, rename or remove family members, then Save. Tap a photo or initial to add or change their photo.</p>
          {memberEdits.map((edit, i) => (
            <div className="row member-row" key={i}>
              <input value={edit.name} maxLength={40} disabled={membersBusy}
                placeholder="Family member name" aria-label={`Member ${i + 1} name`}
                onChange={e => setMemberEdits(prev =>
                  prev.map((row, j) => (j === i ? { ...row, name: e.target.value } : row)))} />
              {memberEdits.length > 1 && (
                <button type="button" className="member-remove" disabled={membersBusy}
                  aria-label={`Remove ${edit.name || `member ${i + 1}`}`}
                  onClick={() => setMemberEdits(prev => prev.filter((_, j) => j !== i))}>
                  Remove
                </button>
              )}
            </div>
          ))}
          {memberEdits.length < 12 && (
            <button type="button" className="link" disabled={membersBusy}
              onClick={() => setMemberEdits(prev => [...prev, { original: "", name: "" }])}>
              + Add member
            </button>
          )}
          {membersError && <p className="error" role="alert">{membersError}</p>}
          <button type="button" className="primary wide" disabled={membersBusy}
            onClick={() => void handleSaveMembers()}>
            {membersBusy ? "Saving…" : "Save family members"}
          </button>
          {PEOPLE.map(p => (
            <article key={p} className="card static">
              <div className="card-main"><strong>{p}</strong>
                <span className="meta">{items.filter(i => !i.done && i.person === p).length} for them · {items.filter(i => !i.done && isAssignedTo(i, p)).length} assigned</span>
              </div>
              {p === "Everyone" ? (
                <PersonAvatar name={p} photo={memberPhotos[p]} />
              ) : (
                <span className="member-photo-actions">
                  <button className="avatar-btn" disabled={photoBusy === p}
                    aria-label={memberPhotos[p] ? `Change photo for ${p}` : `Add photo for ${p}`}
                    onClick={() => {
                      photoTargetRef.current = p;
                      photoFileRef.current?.click();
                    }}>
                    <PersonAvatar name={p} photo={memberPhotos[p]} />
                    <span className="avatar-edit" aria-hidden="true">📷</span>
                  </button>
                  {memberPhotos[p] && (
                    <button className="link avatar-remove" disabled={photoBusy === p}
                      onClick={() => void removeMemberPhoto(p)}>Remove</button>
                  )}
                </span>
              )}
            </article>
          ))}
          </details>
          <details className="collapse-card"><summary>🔗 Share this board</summary>
          <p className="meta big">Family code</p>
          <div className="invite">{inviteCode || "—"}</div>
          <button className="wide" onClick={() => { void navigator.clipboard?.writeText(inviteCode); setToast("Family code copied"); }}>Copy family code</button>
          <p className="note">Share this code only with your family: members open this app, tap "Log in with code", and see the same board — assignments sync across phones.</p>
          <button className="wide" onClick={() => void handleRotateInviteCode()}>Get a new family code</button>
          <p className="note">Use a new code if the old one was shown to the wrong person. Signed-in phones keep working.</p>
          </details>
        </section>
      )}

      {screen === "settings" && (
        <section>
          <button type="button" className="back-btn" onClick={goBoard}>← Back</button>
          <h2>Settings</h2>

          <details className="collapse-card">
            <summary>🔔 Phone notifications{pushEnabled ? " · On" : ""}</summary>
            <p className="note">Reminders pop up day before + 30 minutes before (morning of if no time set). iPhone: open from the Home Screen icon first.</p>
            {pushEnabled ? (
              <button className="wide" disabled={pushBusy} onClick={() => void handleDisablePush()}>
                {pushBusy ? "Turning off…" : "✓ Phone notifications on — tap to turn off"}
              </button>
            ) : (
              <button className="primary wide" disabled={pushBusy} onClick={() => void handleEnablePush()}>
                {pushBusy ? "Enabling…" : "🔔 Enable phone notifications"}
              </button>
            )}
            {pushMessage && <p className="note" role="status">{pushMessage}</p>}
            <p className="note"><strong>Sound &amp; alert style:</strong> your phone controls these. iPhone: Settings → Notifications → SnapNudge → turn on Sounds, and pick Banners or Alerts. Android: Settings → Apps → SnapNudge → Notifications → pick a sound. SnapNudge cannot change the sound itself.</p>
            <p className="note"><strong>When alerts come:</strong> day before + 30 minutes before (morning of if no time), by phone pop-up and email. Marking an item done or paid stops its reminders.</p>
            <button className="wide" onClick={() => void (async () => {
              try {
                if (!("Notification" in window) || Notification.permission !== "granted") {
                  setPushMessage("Turn on phone notifications first, then test.");
                  return;
                }
                const reg = await navigator.serviceWorker.ready;
                await reg.showNotification("SnapNudge test 🔔", {
                  body: "If you heard a sound, alerts are set up right.",
                });
                setPushMessage("Test sent — check your notifications.");
              } catch { setPushMessage("Couldn't send a test just now."); }
            })()}>Send a test notification</button>
          </details>

          <details className="collapse-card">
            <summary>✉️ Recovery email</summary>
            <p className="note">If you forget your family code, we'll email it here.</p>
            <label>Recovery email
              <input type="email" value={familyRecoveryEmail}
                onChange={e => setFamilyRecoveryEmail(e.target.value)}
                placeholder="e.g. you@example.com" disabled={recoverySaveBusy} />
            </label>
            {recoverySaveError && <p className="error" role="alert">{recoverySaveError}</p>}
            <button className="primary wide" disabled={recoverySaveBusy}
              onClick={() => void handleSaveRecoveryEmail()}>
              {recoverySaveBusy ? "Saving…" : "Save recovery email"}
            </button>
          </details>

          <details className="collapse-card">
            <summary>🔄 Gmail / Calendar sync{googleConnections.length > 0
              ? ` · ${googleConnections.map(c => c.memberName).join(", ")} connected`
              : googleConnected ? " · Connected" : ""}</summary>
            {googleConnectionsList}
            {googleConnected && lastSync && (
              <p className="note" role="status">
                Last sync {new Date(lastSync.at).toLocaleString([], {
                  month: "short", day: "numeric", hour: "numeric", minute: "2-digit",
                })}
                {lastSync.gmail && <> · ✉️ Gmail {lastSync.gmail.added} added</>}
                {lastSync.calendar && <> · 📅 Calendar {lastSync.calendar.added} added</>}
              </p>
            )}
            {googleConnectPicker}
            {googleConnected && (
              <button className="wide" disabled={googleSyncing}
                onClick={() => void handleGoogleSync()}>
                {googleSyncing ? "Reading everyone's Gmail/Calendar…" : "Sync now (everyone)"}
              </button>
            )}
            <button className="wide" onClick={() => setScreen("automatic")}>
              How automatic sync works
            </button>
          </details>

          <details className="collapse-card">
            <summary>🚪 Log out / switch board</summary>
            <p className="note">Leave this board on this phone and log in with a different family code. Nothing is deleted.</p>
            <button className="wide" onClick={switchFamily}>Log out / switch board</button>
          </details>

          <HelpSuggestionsCard onSent={setToast} />
          <PrivacyTermsCard />
        </section>
      )}
      {photoCrop && (
        <div className="crop-overlay" role="dialog" aria-modal="true" aria-label={`Crop photo for ${photoLabel(photoCrop.person)}`}>
          <div className="crop-card">
            <h3>Crop photo for {photoLabel(photoCrop.person)}</h3>
            <p className="note">Drag the photo to position it, zoom to fit the circle.</p>
            <div className="crop-circle"
              onPointerDown={e => {
                (e.target as HTMLElement).setPointerCapture(e.pointerId);
                cropDragRef.current = { px: e.clientX, py: e.clientY, x: photoCrop.x, y: photoCrop.y };
              }}
              onPointerMove={e => {
                const drag = cropDragRef.current;
                if (!drag) return;
                setPhotoCrop(prev => prev ? clampCrop({
                  ...prev, x: drag.x + e.clientX - drag.px, y: drag.y + e.clientY - drag.py,
                }) : prev);
              }}
              onPointerUp={() => { cropDragRef.current = null; }}
              onPointerCancel={() => { cropDragRef.current = null; }}>
              <img src={photoCrop.url} alt="" draggable={false}
                style={{
                  width: photoCrop.width * Math.max(240 / photoCrop.width, 240 / photoCrop.height) * photoCrop.zoom,
                  height: photoCrop.height * Math.max(240 / photoCrop.width, 240 / photoCrop.height) * photoCrop.zoom,
                  transform: `translate(calc(-50% + ${photoCrop.x}px), calc(-50% + ${photoCrop.y}px))`,
                }} />
            </div>
            <label className="crop-zoom">Zoom
              <input type="range" min={1} max={3} step={0.01} value={photoCrop.zoom}
                aria-label="Zoom photo"
                onChange={e => setPhotoCrop(prev => prev
                  ? clampCrop({ ...prev, zoom: Number(e.target.value) }) : prev)} />
            </label>
            <div className="row">
              <button className="wide" disabled={photoBusy === photoCrop.person}
                onClick={closePhotoCrop}>Cancel</button>
              <button className="primary wide" disabled={photoBusy === photoCrop.person}
                onClick={() => void savePhotoCrop()}>
                {photoBusy === photoCrop.person ? "Saving…" : "Save photo"}
              </button>
            </div>
          </div>
        </div>
      )}
      <nav className="bottom-nav" aria-label="Main">
        <button className={screen === "board" || screen === "item" ? "nav-btn active" : "nav-btn"}
          onClick={() => setScreen("board")}><span className="nav-icon">🏠</span>Board</button>
        <button className={screen === "shopping" ? "nav-btn active" : "nav-btn"}
          onClick={() => setScreen("shopping")}><span className="nav-icon">🛒</span>Shopping
          {shoppingOpen > 0 && <span className="nav-badge">{shoppingOpen}</span>}</button>
        <button className={screen === "add" || screen === "confirm" ? "nav-btn active" : "nav-btn"}
          onClick={() => setScreen("add")}><span className="nav-icon">＋</span>Add</button>
        <button className={screen === "menu" || screen === "automatic" ? "nav-btn active" : "nav-btn"}
          onClick={() => setScreen("menu")}><span className="nav-icon">☰</span>Menu</button>
        <button className={screen === "settings" ? "nav-btn active" : "nav-btn"}
          onClick={() => setScreen("settings")}><span className="nav-icon">⚙️</span>Settings</button>
      </nav>
      {toast && (
        <div className="toast" role="status">
          {toast}
          {undoItemIds.length > 0 && <button className="toast-undo" onClick={() => void undoAutoSave()}>Undo</button>}
          {undoDoneItem && <button className="toast-undo" onClick={() => { const it = undoDoneItem; setUndoDoneItem(null); setToast(""); void toggleDone(it, true); }}>Undo</button>}
        </div>
      )}
    </main>
  );
}
