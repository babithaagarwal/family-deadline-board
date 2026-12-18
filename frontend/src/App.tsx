import { useEffect, useState } from "react";
import { listItems } from "./api/client";
// Screens to port from the Muse prototype: Board, Add, Confirm, Item, Family.
export default function App() {
  const [items, setItems] = useState<any[]>([]);
  const familyId = localStorage.getItem("familyId") ?? "";
  useEffect(() => { if (familyId) listItems(familyId).then(setItems); }, [familyId]);
  return (
    <main style={{ fontFamily: "system-ui", maxWidth: 480, margin: "0 auto", padding: 16 }}>
      <h1>Family Deadline Board</h1>
      <button>📸 Add from a screenshot or photo</button>
      <h2>Today</h2>
      {items.length === 0 ? <p>No items yet. Add your first notice.</p> :
        items.map(i => <article key={i.id}><strong>{i.title}</strong> — {i.person} · {i.date}
          {i.assignedTo && <span> ✓ Assigned to {i.assignedTo}</span>}</article>)}
    </main>
  );
}
