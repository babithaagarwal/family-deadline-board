import { useEffect, useMemo, useRef, useState } from "react";
import "./styles.css";

type Person = "Babitha" | "Suresh" | "Aarushi" | "Ishita";
type Category = "school" | "appointment" | "bill" | "coupon" | "signup" | "other";
type Screen = "board" | "add" | "confirm" | "item" | "family" | "automatic";

interface BoardItem {
  id: string;
  title: string;
  person: Person;
  category: Category;
  date: string; // yyyy-mm-dd
  time?: string;
  location?: string;
  amount?: string;
  actionNeeded?: string;
  assignedTo?: Person | "";
  done: boolean;
  sourceText?: string;
}

const PEOPLE: Person[] = ["Babitha", "Suresh", "Aarushi", "Ishita"];
const CATEGORIES: Category[] = ["school", "appointment", "bill", "coupon", "signup", "other"];
const STORAGE_KEY = "family-deadline-board-items-v1";
const SYNC_KEY = "family-deadline-board-sync-v1";
const INVITE_CODE = "AGARWAL-2026";

function iso(offsetDays: number): string {
  const d = new Date();
  d.setDate(d.getDate() + offsetDays);
  return d.toISOString().slice(0, 10);
}

function seedItems(): BoardItem[] {
  return [
    { id: "seed-1", title: "Half-day dismissal — pick up early", person: "Ishita", category: "school", date: iso(0), time: "12:15", actionNeeded: "Pick up early", assignedTo: "", done: false, sourceText: "Elementary dismissal 12:15pm on half-day." },
    { id: "seed-2", title: "Half-day dismissal — middle school", person: "Aarushi", category: "school", date: iso(0), time: "11:30", actionNeeded: "Pick up early", assignedTo: "Suresh", done: false, sourceText: "Middle School dismissal 11:30am on half-day." },
    { id: "seed-3", title: "Orthodontics appointment", person: "Aarushi", category: "appointment", date: iso(4), time: "12:20", location: "Team Memphis Orthodontics", actionNeeded: "Leave by 11:45am", assignedTo: "Babitha", done: false, sourceText: "Appointment reminder: 12:20pm." },
    { id: "seed-4", title: "Electric bill due", person: "Babitha", category: "bill", date: iso(3), amount: "$142.60", actionNeeded: "Pay online", assignedTo: "", done: false, sourceText: "Your electric bill is due this week." },
    { id: "seed-5", title: "Coupon expires — 40% off", person: "Babitha", category: "coupon", date: iso(2), actionNeeded: "Use before expiry", assignedTo: "", done: false, sourceText: "40% off coupon expires soon." },
    { id: "seed-6", title: "Dress-up day at school", person: "Ishita", category: "school", date: iso(6), actionNeeded: "Lay out outfit the night before", assignedTo: "", done: false, sourceText: "Holiday dress-up day this week." },
    { id: "seed-7", title: "FBLA adviser follow-up", person: "Aarushi", category: "signup", date: iso(10), actionNeeded: "Ask about late registration", assignedTo: "Babitha", done: false, sourceText: "State conference Feb 28–Mar 3, Chattanooga." },
  ];
}

function loadItems(): BoardItem[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) return JSON.parse(raw) as BoardItem[];
  } catch { /* fall through to seed */ }
  return seedItems();
}

function sectionFor(date: string): "Today" | "This week" | "Later" {
  const today = iso(0);
  const weekEnd = iso(7);
  if (date <= today) return "Today";
  if (date <= weekEnd) return "This week";
  return "Later";
}

function prettyDate(date: string): string {
  const d = new Date(date + "T12:00:00");
  return d.toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" });
}

interface Draft {
  title: string; person: Person; category: Category; date: string; time: string;
  location: string; amount: string; actionNeeded: string; assignedTo: Person | "";
  sourceText: string; imageUrl?: string;
}

const emptyDraft = (): Draft => ({
  title: "", person: "Ishita", category: "school", date: iso(1), time: "",
  location: "", amount: "", actionNeeded: "", assignedTo: "", sourceText: "",
});

// Placeholder extraction: simple keyword heuristics only. Real AI extraction
// plugs in here later; the confirm screen is where a parent verifies.
function draftFromText(text: string): Draft {
  const lower = text.toLowerCase();
  const person: Person = PEOPLE.find(p => lower.includes(p.toLowerCase())) ?? "Ishita";
  const category: Category =
    /bill|pay|due \$/.test(lower) ? "bill" :
    /coupon|% off|expires/.test(lower) ? "coupon" :
    /appointment|doctor|dentist|ortho/.test(lower) ? "appointment" :
    /sign.?up|register/.test(lower) ? "signup" : "school";
  const timeMatch = text.match(/(\d{1,2}:\d{2}\s*(?:am|pm)?)/i);
  const amountMatch = text.match(/\$[\d,]+(?:\.\d{2})?/);
  const firstLine = text.trim().split("\n")[0]?.slice(0, 80) ?? "";
  return {
    ...emptyDraft(), title: firstLine, person, category,
    time: timeMatch ? timeMatch[1] : "", amount: amountMatch ? amountMatch[0] : "",
    sourceText: text.trim(),
  };
}

export default function App() {
  const [screen, setScreen] = useState<Screen>("board");
  const [items, setItems] = useState<BoardItem[]>(loadItems);
  const [filter, setFilter] = useState<Person | "All">("All");
  const [selectedId, setSelectedId] = useState<string>("");
  const [draft, setDraft] = useState<Draft>(emptyDraft());
  const [pasteText, setPasteText] = useState("");
  const [toast, setToast] = useState("");
  const [sync, setSync] = useState<{ gmail: boolean; calendar: boolean }>(() => {
    try { return JSON.parse(localStorage.getItem(SYNC_KEY) ?? "{}"); } catch { return { gmail: false, calendar: false }; }
  });
  const fileRef = useRef<HTMLInputElement>(null);

  useEffect(() => { localStorage.setItem(STORAGE_KEY, JSON.stringify(items)); }, [items]);
  useEffect(() => { localStorage.setItem(SYNC_KEY, JSON.stringify(sync)); }, [sync]);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => setToast(""), 3500);
    return () => clearTimeout(t);
  }, [toast]);

  const visible = useMemo(
    () => items.filter(i => filter === "All" || i.person === filter || i.assignedTo === filter)
               .sort((a, b) => (a.date + (a.time ?? "")).localeCompare(b.date + (b.time ?? ""))),
    [items, filter],
  );
  const selected = items.find(i => i.id === selectedId);
  const needsOwner = items.filter(i => !i.done && !i.assignedTo).length;

  function onPhoto(file: File | undefined) {
    if (!file) return;
    const imageUrl = URL.createObjectURL(file);
    setDraft({ ...emptyDraft(), imageUrl, sourceText: `Photo: ${file.name} — AI reading is a placeholder in this version; check and fill the fields below.` });
    setScreen("confirm");
  }

  function saveDraft() {
    if (!draft.title.trim()) { setToast("Give it a title first"); return; }
    const item: BoardItem = {
      id: `item-${Date.now()}`, title: draft.title.trim(), person: draft.person,
      category: draft.category, date: draft.date, time: draft.time || undefined,
      location: draft.location || undefined, amount: draft.amount || undefined,
      actionNeeded: draft.actionNeeded || undefined, assignedTo: draft.assignedTo,
      done: false, sourceText: draft.sourceText || undefined,
    };
    setItems(prev => [...prev, item]);
    setDraft(emptyDraft()); setPasteText("");
    setScreen("board");
    setToast(draft.assignedTo ? `Saved — assigned to ${draft.assignedTo}` : "Saved to the board");
  }

  function updateItem(id: string, patch: Partial<BoardItem>) {
    setItems(prev => prev.map(i => (i.id === id ? { ...i, ...patch } : i)));
  }

  const draftForm = (
    <div className="form">
      {draft.imageUrl && <img className="preview" src={draft.imageUrl} alt="Uploaded notice" />}
      <label>Title<input value={draft.title} onChange={e => setDraft({ ...draft, title: e.target.value })} placeholder="e.g. Half-day dismissal" /></label>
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
      <div className="row">
        <label>Date<input type="date" value={draft.date} onChange={e => setDraft({ ...draft, date: e.target.value })} /></label>
        <label>Time<input value={draft.time} onChange={e => setDraft({ ...draft, time: e.target.value })} placeholder="12:15pm" /></label>
      </div>
      <div className="row">
        <label>Amount<input value={draft.amount} onChange={e => setDraft({ ...draft, amount: e.target.value })} placeholder="$" /></label>
        <label>Assign to
          <select value={draft.assignedTo} onChange={e => setDraft({ ...draft, assignedTo: e.target.value as Person | "" })}>
            <option value="">Needs owner</option>
            {PEOPLE.map(p => <option key={p}>{p}</option>)}
          </select>
        </label>
      </div>
      <label>Action needed<input value={draft.actionNeeded} onChange={e => setDraft({ ...draft, actionNeeded: e.target.value })} placeholder="e.g. Pick up early" /></label>
      <label>Location<input value={draft.location} onChange={e => setDraft({ ...draft, location: e.target.value })} /></label>
    </div>
  );

  return (
    <main className="app">
      <header className="topbar">
        <div>
          <h1>Family Deadline Board</h1>
          <p className="subtitle">{needsOwner > 0 ? `${needsOwner} need${needsOwner === 1 ? "s" : ""} an owner` : "Everything has an owner ✓"}</p>
        </div>
        <button className="ghost" onClick={() => setScreen("family")}>Family</button>
      </header>

      {screen === "board" && (
        <>
          <section className="upload-card">
            <div className="upload-title">📸 Add from a screenshot or photo</div>
            <p>Screenshot a school notice, bill or coupon — confirm the deadline, done.</p>
            <div className="row">
              <button className="primary" onClick={() => fileRef.current?.click()}>Upload photo</button>
              <button onClick={() => setScreen("add")}>Paste / manual add</button>
            </div>
            <input ref={fileRef} type="file" accept="image/*" hidden onChange={e => onPhoto(e.target.files?.[0])} />
            <button className="link" onClick={() => setScreen("automatic")}>Prefer automatic? Connect Gmail &amp; Google Calendar</button>
          </section>

          <nav className="chips" aria-label="Filter by person">
            {(["All", ...PEOPLE] as const).map(p => (
              <button key={p} className={filter === p ? "chip active" : "chip"} onClick={() => setFilter(p)}>
                {p}{p !== "All" ? ` (${items.filter(i => !i.done && (i.person === p || i.assignedTo === p)).length})` : ""}
              </button>
            ))}
          </nav>

          {(["Today", "This week", "Later"] as const).map(section => {
            const inSection = visible.filter(i => sectionFor(i.date) === section);
            if (inSection.length === 0) return null;
            return (
              <section key={section}>
                <h2>{section}</h2>
                {inSection.map(item => (
                  <article key={item.id} className={item.done ? "card done" : "card"} onClick={() => { setSelectedId(item.id); setScreen("item"); }}>
                    <div className="card-main">
                      <strong>{item.title}</strong>
                      <span className="meta">{item.person} · {prettyDate(item.date)}{item.time ? ` · ${item.time}` : ""}{item.amount ? ` · ${item.amount}` : ""}</span>
                      {item.actionNeeded && <span className="meta">{item.actionNeeded}</span>}
                    </div>
                    {item.assignedTo
                      ? <span className="badge assigned">✓ {item.assignedTo}</span>
                      : <span className="badge needs">Needs owner</span>}
                  </article>
                ))}
              </section>
            );
          })}
          {visible.length === 0 && <p className="empty">Nothing here. Add your first notice above.</p>}
        </>
      )}

      {screen === "add" && (
        <section>
          <button className="link" onClick={() => setScreen("board")}>← Board</button>
          <h2>Add a deadline</h2>
          <div className="upload-card">
            <div className="upload-title">📸 Screenshot or photo</div>
            <button className="primary" onClick={() => fileRef.current?.click()}>Upload photo</button>
            <input ref={fileRef} type="file" accept="image/*" hidden onChange={e => onPhoto(e.target.files?.[0])} />
          </div>
          <label className="block">Or paste the notice text
            <textarea rows={5} value={pasteText} onChange={e => setPasteText(e.target.value)} placeholder="Paste a school notice, bill, coupon…" />
          </label>
          <button className="primary wide" disabled={!pasteText.trim()} onClick={() => { setDraft(draftFromText(pasteText)); setScreen("confirm"); }}>
            Read it and confirm
          </button>
          <h3>Manual add</h3>
          {draftForm}
          <button className="primary wide" onClick={saveDraft}>Save to board</button>
        </section>
      )}

      {screen === "confirm" && (
        <section>
          <button className="link" onClick={() => setScreen("board")}>← Board</button>
          <h2>Confirm deadline</h2>
          <p className="note">Nothing is saved until you tap Save. AI reading is a placeholder in this version — check every field.</p>
          {draft.sourceText && (
            <blockquote className="source"><span>Source</span>{draft.sourceText}</blockquote>
          )}
          {draftForm}
          <button className="primary wide" onClick={saveDraft}>Save to board</button>
          <button className="wide" onClick={() => { setDraft(emptyDraft()); setScreen("board"); }}>Discard</button>
        </section>
      )}

      {screen === "item" && selected && (
        <section>
          <button className="link" onClick={() => setScreen("board")}>← Board</button>
          <h2>{selected.title}</h2>
          <p className="meta big">{selected.person} · {selected.category} · {prettyDate(selected.date)}{selected.time ? ` · ${selected.time}` : ""}</p>
          {selected.location && <p className="meta big">📍 {selected.location}</p>}
          {selected.amount && <p className="meta big">Amount: {selected.amount}</p>}
          {selected.actionNeeded && <p className="meta big">Action: {selected.actionNeeded}</p>}
          {selected.sourceText && <blockquote className="source"><span>Source</span>{selected.sourceText}</blockquote>}
          <h3>Assign owner</h3>
          <div className="chips">
            {PEOPLE.map(p => (
              <button key={p} className={selected.assignedTo === p ? "chip active" : "chip"}
                onClick={() => { updateItem(selected.id, { assignedTo: p }); setToast(`Assigned to ${p} — it's on ${p}'s board now`); }}>
                {p}
              </button>
            ))}
          </div>
          <p className="note">Reminders: day before + morning of (defaults).</p>
          <button className="primary wide" onClick={() => { updateItem(selected.id, { done: !selected.done }); setScreen("board"); }}>
            {selected.done ? "Mark not done" : "Mark done ✓"}
          </button>
          <button className="danger wide" onClick={() => { setItems(prev => prev.filter(i => i.id !== selected.id)); setScreen("board"); setToast("Deleted"); }}>
            Delete
          </button>
        </section>
      )}

      {screen === "automatic" && (
        <section>
          <button className="link" onClick={() => setScreen("board")}>← Board</button>
          <h2>Automatic sync</h2>
          <p className="note">Options save now; live reading is <strong>not live yet</strong>.</p>
          <div className="connect-card">
            <div><strong>✉️ Gmail</strong><p>Find school notices, bills and coupons; propose deadlines for your confirmation.</p></div>
            <button className={sync.gmail ? "" : "primary"} onClick={() => setSync({ ...sync, gmail: !sync.gmail })}>
              {sync.gmail ? "Disconnect Gmail" : "Connect Gmail"}
            </button>
            {sync.gmail && <span className="badge needs">Option on · not live yet</span>}
          </div>
          <div className="connect-card">
            <div><strong>📅 Google Calendar</strong><p>Show board items on your calendar and import events.</p></div>
            <button className={sync.calendar ? "" : "primary"} onClick={() => setSync({ ...sync, calendar: !sync.calendar })}>
              {sync.calendar ? "Disconnect Calendar" : "Connect Google Calendar"}
            </button>
            {sync.calendar && <span className="badge needs">Option on · not live yet</span>}
          </div>
          <p className="note">Privacy: nothing is read until live sync ships and you approve access. Deadlines are never auto-saved.</p>
          <details><summary>How it will work</summary>
            <p>Gmail/Calendar items become draft deadlines on a confirm screen, exactly like a screenshot. You tap Save or discard.</p>
          </details>
        </section>
      )}

      {screen === "family" && (
        <section>
          <button className="link" onClick={() => setScreen("board")}>← Board</button>
          <h2>Family</h2>
          <button className="primary wide" onClick={() => setScreen("automatic")}>Automatic sync — Gmail &amp; Calendar</button>
          {PEOPLE.map(p => (
            <article key={p} className="card">
              <div className="card-main"><strong>{p}</strong>
                <span className="meta">{items.filter(i => !i.done && i.person === p).length} for them · {items.filter(i => !i.done && i.assignedTo === p).length} assigned</span>
              </div>
              <span className="avatar">{p[0]}</span>
            </article>
          ))}
          <h3>Invite family</h3>
          <p className="meta big">Invite code</p>
          <div className="invite">{INVITE_CODE}</div>
          <button className="wide" onClick={() => { void navigator.clipboard?.writeText(INVITE_CODE); setToast("Invite code copied"); }}>Copy invite code</button>
          <p className="note">Real cross-phone sharing arrives with the backend deploy; this version saves on this device.</p>
          <h3>Reminder defaults</h3>
          <p className="note">Day before + morning of, for every item.</p>
        </section>
      )}

      {toast && <div className="toast" role="status">{toast}</div>}
    </main>
  );
}
