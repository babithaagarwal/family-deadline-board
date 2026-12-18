const BASE = import.meta.env.VITE_API_BASE ?? "http://localhost:8080/api";
export async function listItems(familyId: string) {
  const r = await fetch(`${BASE}/families/${familyId}/items`); return r.json();
}
export async function addItem(familyId: string, item: unknown) {
  const r = await fetch(`${BASE}/families/${familyId}/items`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(item) });
  return r.json();
}
export async function assignItem(id: string, assignedTo: string) {
  const r = await fetch(`${BASE}/items/${id}/assign`, {
    method: "PATCH", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ assignedTo }) });
  return r.json();
}
