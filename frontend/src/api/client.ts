// API client for the live SnapNudge backend.
// Render's free tier cold-starts (~30-60s), so requests get a generous
// timeout and the UI shows a "Waking up the board…" state meanwhile.
export const API_BASE =
  (import.meta.env.VITE_API_BASE as string | undefined)?.replace(/\/$/, "") ??
  "https://family-deadline-board-api.onrender.com/api";

export interface ApiFamily {
  id: string;
  name?: string | null;
  // Returned only when establishing a session (create/join/handoff).
  inviteCode?: string;
  accessToken?: string;
  recoveryEmail?: string | null;
  members?: string[] | null;
  // Server-side Google connection state (token never leaves backend).
  googleConnected?: boolean;
  googleConnectedSources?: GoogleSource[] | null;
  // Latest completed sync (hourly server job or any phone), stamped
  // server-side. Null added = that source was not part of that sync.
  googleLastSyncAtMillis?: number | null;
  googleLastGmailAdded?: number | null;
  googleLastCalendarAdded?: number | null;
  // Per-member Google connections (each member connects their own
  // account; summaries only, tokens stay server-side).
  googleConnections?: GoogleConnectionSummary[] | null;
}

export interface GoogleConnectionSummary {
  id: string;
  memberName: string;
  googleAccount?: string | null;
  sources: GoogleSource[];
  lastSyncAtMillis?: number | null;
  lastGmailAdded?: number | null;
  lastCalendarAdded?: number | null;
}

// Backend BoardItem as serialized by Jackson. LocalDate/LocalTime may arrive
// as ISO strings ("2026-12-18", "12:15:00") or arrays ([2026,12,18], [12,15])
// depending on Jackson config, so both shapes are declared here and
// normalized in App.tsx.
export interface ApiBoardItem {
  id: string;
  familyId?: string;
  title: string;
  person?: string | null;
  hosts?: string | null;
  category?: string | null;
  date?: string | number[] | null;
  time?: string | number[] | null;
  location?: string | null;
  amount?: string | null;
  actionNeeded?: string | null;
  assignedTo?: string | null;
  done?: boolean;
  sourceText?: string | null;
  source?: string | null; // gmail|calendar for synced items
  sourceMember?: string | null; // member name whose account it came from
  confidence?: number | null;
}

export interface NewBoardItem {
  title: string;
  person: string;
  hosts?: string;
  category: string;
  date?: string; // yyyy-mm-dd; omitted for shopping items (no date)
  time?: string; // HH:mm (24h) for Jackson LocalTime
  location?: string;
  amount?: string;
  actionNeeded?: string;
  assignedTo?: string;
  done: boolean;
  sourceText?: string;
  source?: string; // gmail|calendar for synced items
  sourceMember?: string; // member name whose account it came from
}

const TIMEOUT_MS = 90_000; // covers Render free-tier cold start
export const ACCESS_TOKEN_KEY = "snapnudge-access-token";

export function getAccessToken(): string {
  try { return localStorage.getItem(ACCESS_TOKEN_KEY) ?? ""; } catch { return ""; }
}

export function setAccessToken(token: string) {
  try {
    if (token) localStorage.setItem(ACCESS_TOKEN_KEY, token);
    else localStorage.removeItem(ACCESS_TOKEN_KEY);
  } catch { /* storage unavailable */ }
}

function rememberSession(family: ApiFamily): ApiFamily {
  if (family.accessToken) setAccessToken(family.accessToken);
  return family;
}

async function request<T>(path: string, init?: RequestInit, timeoutMs = TIMEOUT_MS): Promise<T> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(`${API_BASE}${path}`, {
      ...init,
      signal: controller.signal,
      headers: {
        "Content-Type": "application/json",
        ...(getAccessToken()
          ? { Authorization: `Bearer ${getAccessToken()}` } : {}),
        ...(init?.headers ?? {}),
      },
    });
    if (!res.ok) {
      // Surface the server's plain-language reason (e.g. AI busy) so
      // the UI can say what happened instead of a generic failure.
      let message = `API ${res.status} on ${path}`;
      try {
        const body = await res.json() as { error?: string };
        if (body?.error) message = body.error;
      } catch { /* keep generic message */ }
      throw new Error(message);
    }
    if (res.status === 204) return undefined as T;
    const text = await res.text();
    return (text ? JSON.parse(text) : undefined) as T;
  } finally {
    clearTimeout(timer);
  }
}

export async function createFamily(
  name: string, recoveryEmail: string | undefined, members: string[],
): Promise<ApiFamily> {
  return rememberSession(await request<ApiFamily>("/families", {
    method: "POST",
    body: JSON.stringify({
      name, members, recoveryEmail: recoveryEmail?.trim() || undefined,
    }),
  }));
}

export function getFamily(familyId: string): Promise<ApiFamily> {
  return request<ApiFamily>(`/families/${familyId}`);
}

// Add / remove / rename members. Renames map old name -> new name so the
// backend can carry items and photos over; removed members' items fall
// back to Everyone.
export function updateMembers(
  familyId: string, members: string[], renames: Record<string, string>,
): Promise<ApiFamily> {
  return request<ApiFamily>(`/families/${familyId}/members`, {
    method: "PATCH",
    body: JSON.stringify({ members, renames }),
  });
}

// Ask the backend to email the family code to the recovery address on
// file. The response is intentionally generic either way.
export function recoverCode(email: string): Promise<{ message: string }> {
  return request<{ message: string }>("/families/recover", {
    method: "POST",
    body: JSON.stringify({ email: email.trim() }),
  });
}

// Home Screen handoff: mint a one-time token while logged in, put
// it in the URL before Add to Home Screen, and the installed app
// (separate storage on iOS) redeems it instead of asking for the
// family code again.
export function createHomeHandoff(
  familyId: string,
): Promise<{ token: string; expiresAtMillis: number }> {
  return request(`/families/${familyId}/home-handoff`, { method: "POST" });
}

export async function redeemHomeHandoff(token: string): Promise<ApiFamily> {
  return rememberSession(await request<ApiFamily>("/home-handoff/redeem", {
    method: "POST",
    body: JSON.stringify({ token }),
  }));
}

export async function joinFamily(code: string): Promise<ApiFamily> {
  return rememberSession(await request<ApiFamily>(
    `/families/join/${encodeURIComponent(code.trim().toUpperCase())}`));
}

export function rotateInviteCode(
  familyId: string,
): Promise<{ inviteCode: string }> {
  return request(`/families/${familyId}/invite-code/rotate`, {
    method: "POST",
  });
}

// Attach or update the recovery email on an existing board.
export function setRecoveryEmail(familyId: string, email: string): Promise<ApiFamily> {
  return request<ApiFamily>(`/families/${familyId}/recovery-email`, {
    method: "PATCH",
    body: JSON.stringify({ email: email.trim() }),
  });
}

// Rename the board / family (Menu). Code, members and items stay.
export function updateFamilyName(familyId: string, name: string): Promise<ApiFamily> {
  return request<ApiFamily>(`/families/${familyId}`, {
    method: "PATCH",
    body: JSON.stringify({ name: name.trim() }),
  });
}

export function listItems(familyId: string): Promise<ApiBoardItem[]> {
  return request<ApiBoardItem[]>(`/families/${familyId}/items`);
}

export function addItem(familyId: string, item: NewBoardItem): Promise<ApiBoardItem> {
  return request<ApiBoardItem>(`/families/${familyId}/items`, {
    method: "POST",
    body: JSON.stringify(item),
  });
}

// Full edit of a board/shopping item. Explicit empty strings clear
// optional fields (date/time/hosts/place/amount/action) server-side.
export type UpdateBoardItem = Omit<NewBoardItem, "done" | "sourceText" | "source">;
export function updateItem(id: string, item: UpdateBoardItem): Promise<ApiBoardItem> {
  return request<ApiBoardItem>(`/items/${id}`, {
    method: "PATCH",
    body: JSON.stringify(item),
  });
}

export function assignItem(id: string, assignedTo: string): Promise<ApiBoardItem> {
  return request<ApiBoardItem>(`/items/${id}/assign`, {
    method: "PATCH",
    body: JSON.stringify({ assignedTo }),
  });
}

export function toggleDoneItem(id: string): Promise<ApiBoardItem> {
  return request<ApiBoardItem>(`/items/${id}/done`, { method: "PATCH" });
}

export function deleteItem(id: string): Promise<void> {
  return request<void>(`/items/${id}`, { method: "DELETE" });
}

// --- AI extraction (Gemini, server-side) ---
// Returns a draft for the confirm screen; never saves anything.
// Throws on 503 (AI not configured / failed) so callers can fall back
// to manual entry.
export interface ExtractionDraft {
  title: string; // exact printed event/item name, names included
  person: string; // one of the people sent, or "" if unclear
  hosts?: string; // host/organizer names as printed, separate from person
  category: string;
  date: string; // yyyy-mm-dd, or "" for shopping with no buy-by date
  time: string; // HH:mm 24h, or ""
  location: string;
  amount: string;
  actionNeeded: string;
  sourceText: string;
  confidence: number; // 0-1
  needsConfirm?: boolean;
}

export function extractPhoto(
  imageBase64: string, mimeType: string, today: string, people: string[],
  mode?: "shopping",
): Promise<ExtractionDraft> {
  return request<ExtractionDraft>("/extract/photo", {
    method: "POST",
    body: JSON.stringify({ imageBase64, mimeType, today, people, mode }),
  }, 120_000);
}

export function extractText(
  text: string, today: string, people: string[],
): Promise<ExtractionDraft> {
  return request<ExtractionDraft>("/extract/text", {
    method: "POST",
    body: JSON.stringify({ text, today, people }),
  }, 120_000);
}

// --- Google Gmail / Calendar sync (read-only, proposals only) ---
// The family picks Gmail only, Calendar only, or both; connect requests
// only those scopes and sync only fetches those sources. Sync returns
// proposed dates/reminders for the frontend to auto-save or confirm.
export type GoogleSource = "gmail" | "calendar";

export interface GoogleProposal extends ExtractionDraft {
  source: GoogleSource;
  // Whose Google account it came from.
  memberName?: string;
  connectionId?: string;
}

// Per-source tallies from one sync: messages/events read, proposals
// kept (near/future dates), and the rest skipped server-side.
export interface GoogleSourceCounts { found: number; kept: number; skipped: number; reasons?: Record<string, number>; }
export interface GoogleSyncResult {
  proposals: GoogleProposal[];
  counts: Partial<Record<GoogleSource, GoogleSourceCounts>>;
}

// member = whose connection this is; each family member connects
// their own Google account without overwriting anyone else's. The
// authenticated app first mints a short-lived, single-use connect link.
export async function googleConnectUrl(
  familyId: string, sources: GoogleSource[], member?: string,
): Promise<string> {
  const result = await request<{ url: string }>(
    `/families/${familyId}/google/connect-link`, {
      method: "POST",
      body: JSON.stringify({ sources, memberName: member }),
    });
  return result.url;
}

export async function syncGoogle(
  familyId: string, people: string[], sources: GoogleSource[],
): Promise<GoogleSyncResult> {
  const raw = await request<GoogleSyncResult | GoogleProposal[]>(
    `/families/${familyId}/google/sync`, {
      method: "POST",
      body: JSON.stringify({ people, sources }),
    });
  // Older backends returned the proposals array alone.
  if (Array.isArray(raw)) return { proposals: raw, counts: {} };
  return { proposals: raw.proposals ?? [], counts: raw.counts ?? {} };
}

// Report a phone sync's actual additions (per source synced) so the
// server stamps the true last-sync time + counts for Settings.
export function reportGoogleSyncResult(
  familyId: string,
  added: Partial<Record<GoogleSource, number>>,
  perConnection?: Array<{
    connectionId: string;
    gmailAdded?: number;
    calendarAdded?: number;
  }>,
): Promise<{ googleLastSyncAtMillis: number }> {
  return request(`/families/${familyId}/google/sync-result`, {
    method: "POST",
    body: JSON.stringify({
      ...(added.gmail !== undefined ? { gmailAdded: added.gmail } : {}),
      ...(added.calendar !== undefined
        ? { calendarAdded: added.calendar } : {}),
      ...(perConnection?.length ? { connections: perConnection } : {}),
    }),
  });
}

// Disconnect one member's Google connection (Settings): backend
// revokes + deletes only that connection; other members keep
// syncing. Without a connectionId it disconnects everyone.
export function disconnectGoogle(
  familyId: string, connectionId?: string,
): Promise<{ connected: boolean; disconnected?: string[] }> {
  return request(`/families/${familyId}/google/disconnect`, {
    method: "POST",
    body: JSON.stringify(connectionId ? { connectionId } : {}),
  });
}

// --- Web push notifications (VAPID) ---
// Public key comes from the backend; 503 there means push env vars
// are not set yet and the UI says so plainly.
export function getPushPublicKey(): Promise<{ publicKey: string }> {
  return request<{ publicKey: string }>("/push/public-key");
}

export function subscribePush(
  familyId: string,
  subscription: { endpoint: string; keys: { p256dh: string; auth: string } },
): Promise<{ subscribed: boolean }> {
  return request<{ subscribed: boolean }>("/push/subscribe", {
    method: "POST",
    body: JSON.stringify({ familyId, endpoint: subscription.endpoint, keys: subscription.keys }),
  });
}

export function unsubscribePush(endpoint: string): Promise<{ subscribed: boolean }> {
  return request<{ subscribed: boolean }>("/push/unsubscribe", {
    method: "POST",
    body: JSON.stringify({ endpoint }),
  });
}

// --- Family member photos ---
// One small JPEG data URL per person, shared across the family's phones.
export function listMemberPhotos(familyId: string): Promise<Record<string, string>> {
  return request<Record<string, string>>(`/families/${familyId}/photos`);
}

export function setMemberPhoto(
  familyId: string, person: string, photo: string,
): Promise<{ person: string; saved: string }> {
  return request(`/families/${familyId}/photos/${encodeURIComponent(person)}`, {
    method: "PUT",
    body: JSON.stringify({ photo }),
  });
}

export function deleteMemberPhoto(
  familyId: string, person: string,
): Promise<{ removed: string }> {
  return request(`/families/${familyId}/photos/${encodeURIComponent(person)}`, {
    method: "DELETE",
  });
}

// --- In-app feedback ---
// Sends a help/suggestion message to the app owner by email (backend Resend).
export function sendFeedback(
  message: string, name?: string, email?: string,
): Promise<{ sent: boolean }> {
  return request<{ sent: boolean }>("/feedback", {
    method: "POST",
    body: JSON.stringify({
      message: message.trim(),
      name: name?.trim() || undefined,
      email: email?.trim() || undefined,
    }),
  });
}

// --- Routines (daily/weekly medicine, vitamins, pregnancy, habits) ---
export interface ApiRoutine {
  id: string;
  familyId?: string;
  title: string;
  person?: string | null;
  kind?: string | null; // medicine|vitamin|pregnancy|kids|habit|other
  schedule?: string | null; // daily|weekly
  daysOfWeek?: string | null; // weekly: ISO days csv, 1=Mon … 7=Sun
  time?: string | number[] | null;
  reminder?: boolean | null;
  lastDoneDate?: string | number[] | null;
  streak?: number | null;
}

export interface NewRoutine {
  title: string;
  person: string;
  kind: string;
  schedule: "daily" | "weekly";
  daysOfWeek?: string;
  time?: string; // HH:mm
  reminder: boolean;
}

export function listRoutines(familyId: string): Promise<ApiRoutine[]> {
  return request<ApiRoutine[]>(`/families/${familyId}/routines`);
}

export function addRoutine(familyId: string, routine: NewRoutine): Promise<ApiRoutine> {
  return request<ApiRoutine>(`/families/${familyId}/routines`, {
    method: "POST",
    body: JSON.stringify(routine),
  });
}

// Edit a routine; streak/last tick are preserved server-side.
export function updateRoutine(id: string, routine: NewRoutine): Promise<ApiRoutine> {
  return request<ApiRoutine>(`/routines/${id}`, {
    method: "PATCH",
    body: JSON.stringify(routine),
  });
}

// Tick/untick for the phone's local today (yyyy-mm-dd).
export function tickRoutine(id: string, date: string): Promise<ApiRoutine> {
  return request<ApiRoutine>(`/routines/${id}/tick`, {
    method: "PATCH",
    body: JSON.stringify({ date }),
  });
}

export function deleteRoutine(id: string): Promise<void> {
  return request<void>(`/routines/${id}`, { method: "DELETE" });
}
