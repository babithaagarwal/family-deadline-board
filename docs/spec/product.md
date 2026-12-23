# Product specification

## Purpose

SnapNudge helps a household turn scattered notices into one shared, assigned, reminded plan. A member can snap a photo or screenshot, speak, type or paste text, or sync Gmail/Calendar. SnapNudge extracts the important details, places the item on the shared board, assigns an owner, and sends gentle reminders.

Tagline: **Snap a notice, get a gentle nudge.**

## Product principles

- **Family-shared, no chat.** The product is a shared board, not a messaging app.
- **Capture in seconds.** Photo, voice, typed text, and sync should require less effort than manually creating a calendar event.
- **Simple before clever.** Labels must explain themselves. Avoid duplicate controls and decorative complexity.
- **Exact details matter.** Event titles, host names, dates, times, locations, and amounts must be preserved from the source when present.
- **Never guess a person.** If no member is named, the item belongs to `Everyone`.
- **Meaningful reminders only.** Sales, newsletters, and promotional clutter must not become board items.
- **Compact by default.** Every collapsible section starts collapsed.
- **Free by default.** Do not add paid services, domains, or per-message channels without explicit maintainer approval.

## Users and roles

- **Board creator:** creates the family board, manages members, and shares the family code only with intended household members.
- **Board member:** views and edits shared items, shopping, and routines; may connect their own Google account for sync.
- **Beta family:** creates its own separate board. Beta families must never receive another family's code.

Examples in docs and tests use `Example Family`, `Member One`, and `Member Two`.

## Core flows

### Create or join a board

- Creating a board asks for a board name and member names.
- Joining uses a family code shared privately by the board creator.
- The creator appears first in member lists, filter chips, menus, and assignment controls.
- Members are managed explicitly in Menu. Extracted items must not create members.
- Adding the app to the Home Screen should not force a second login when a valid handoff or saved session exists.
- Recovery by email may be offered when a recovery email is attached. Recovery messages must not expose codes to anyone except the verified recovery recipient.

### Snap it

- A member uploads or captures one or more photos/screenshots.
- Each photo is processed independently. Multiple photos may create multiple items.
- Confident extractions with a title and date may auto-save with an undo path.
- Unsure or failed extractions go to a confirmation flow instead of silently saving wrong details.
- The confirmation flow shows the extracted title, person, hosts, category, date, time, location, amount, and action needed for correction.

### Say it

- Voice input uses browser/device speech recognition or keyboard dictation fallback.
- The transcript is sent for structured extraction. Examples: “Dentist tomorrow 3pm” and “Add milk”.
- If speech recognition is unavailable, the member can type or use keyboard dictation in the same flow.
- Shopping voice commands add shopping items; dated commands create board items.

### Type it

- A member can paste or type a notice, invite, bill, or reminder.
- Manual add shows title, date, time, and save first; secondary fields are under more details.
- Date and time controls must not overlap on small screens.

### Sync it

- Each member may connect their own Google account with read-only Gmail and/or Calendar access.
- A phone's owner is never inferred from an existing connection or member order. Until the person explicitly selects their own name on that phone, connect/reconnect/disconnect controls for every member stay unavailable; the name picker remains changeable afterward.
- The board-home connect prompt follows the phone owner: an owner connected to both Gmail and Calendar sees no big Connect button (only the compact connected line); an unselected phone is asked to select its owner's name; an unconnected owner sees Connect my Gmail/Calendar; a partially connected owner is asked only for the missing source (Connect my Gmail or Connect my Calendar).
- Before redirecting to Google for connect/reconnect, show a compact sheet explaining Google's unverified-app warning: tap Advanced if shown, then the underlined "Go to … (unsafe)" link in the red box is Continue; do not tap Back to safety. The sheet has a big Continue to Google button and Cancel.
- Sync runs on demand and periodically on the server so items can appear without opening the app.
- Synced items are shared on the board. The source mailbox and calendar remain private.
- Synced items keep whose account they came from (member name only, never the email address) and show it compactly on the card and detail, e.g. "From Member One · Gmail" or "From Member Two · Calendar". Manual, photo, and voice items show no source label.
- Duplicate items across members are deduplicated. The same appointment arriving with different titles (for example a Calendar event naming the provider and a Gmail reminder naming the appointment kind) lands once when person, date, time, and appointment kind match, even if only one copy carries the address; two different known addresses remain separate.
- Disconnecting one member does not affect other members.
- Settings shows trustworthy sync status: connected member/source, last sync time, and added counts when known.

## Board behavior

- Board home shows capture actions, a collapsed To buy preview, member filters, and dated sections such as Today, This week, and Later.
- `All` shows every item, including `Everyone` items. Selecting a member shows items for or assigned to that member; `Everyone` items are not repeated under every member.
- Items show title, person/assignee, hosts when present, date/time, location when present, category, amount/action when relevant, and done state.
- Location is tappable and opens in a maps application.
- Edit is available for board items through one uniform edit affordance.
- Marking a dated board item done or paid removes it from Board home sections and counts immediately, without deleting it, and offers Undo. Routines ticked for today and shopping Bought behavior are separate. Shopping bought-item cleanup rules do not delete dated board history unless a separate retention rule says so.

## Extraction and assignment rules

Extraction produces structured fields:

- Title
- Person
- Hosts
- Category
- Date
- Time
- Location
- Amount
- Action needed
- Source text
- Confidence

Rules:

- Preserve the exact event name as printed. Do not replace a named event with `Event`, `Party`, `Meeting`, or another generic label.
- Preserve host/organizer names separately from the assigned member.
- If an event is named for a member, assign it to that member.
- If hosts are family members but the event is not named for a member, the item still belongs to `Everyone` unless another rule clearly assigns it.
- If no member is named, use `Everyone`; never guess a child or adult.
- Normalize dates and times deterministically after model extraction.
- Categories include school, appointment, bill, coupon, signup, event, shopping, and other.

## Gmail meaningful-only rule

Gmail sync keeps only meaningful future items, such as:

- Bills or payments due.
- School deadlines, forms, and required actions.
- Appointments.
- RSVPs and sign-ups.
- Deliveries needing someone available.
- Real coupons.
- Real applied-job messages waiting on the member, such as an interview or required action with company and date.

Gmail sync rejects:

- General organization announcements: team or committee selections, registrations/applications/enrollment open to the public or community, tryouts, newsletters, bulletins, and broadcasts. These are kept only when the email shows a named family member is personally registered, selected, invited, or confirmed, an RSVP addressed to them, or a school/payment/appointment action for their child/member. A generic "register by the deadline" announcement is not a family sign-up, and the recipient merely being a board member does not make a broadcast personal. Broadcast items already on the board from Gmail are cleaned up on load/sync; manual and Calendar items are not touched by this rule.
- Sales, deals, newsletters, and holiday notes.
- Job alerts, job listings, and generic opportunities.
- Build, deployment, source-control, and hosting notifications.
- Trade confirmations and routine account notices with no household action.
- Store-credit, VIP-credit, and promotional-credit mail that is not an earned reward or a real coupon.

Past-dated Gmail items are not added, except for the earned-cash check-by exception below. Existing clutter that no longer matches the rule should be cleaned up during sync/load maintenance.

## Coupon rule

A real coupon is one of:

- Earned dollar cash or rewards with an amount.
- A coupon or promo code for a meaningful discount, such as 40% or more or dollars off, with a stated expiry.

If earned cash has no stated expiry, keep it with a clearly labelled check-by date. Never present a check-by date as the real expiry. If expiry is available only inside a retailer app, say so.

## Shopping behavior

- The shopping list is shared by the household and shown before add controls.
- Rows are compact and straight to the point.
- The checkbox marks an item bought directly. Tapping the bought checkbox again moves it back to the active list.
- The Bought section starts collapsed, supports clearing bought items, and auto-deletes bought items after one day.
- Frequent items can be re-added quickly.
- A member can snap an empty package, receipt, or item photo to add a shopping item.
- “Remind me to check” supports selected days/times for checking what has finished at home.
- External price-check links are not shown under shopping items unless a future spec reintroduces them deliberately.
- SnapNudge does not know household stock automatically; members add items as they notice them.

## Routines behavior

- Routines cover medicine, vitamins, pregnancy care, kids' habits, general habits, and other recurring needs.
- Routines appear as a collapsed section on Board home with progress such as `2/4 done`.
- A routine has a title, person, kind, daily or weekly schedule, optional days of week, optional time, and reminder setting.
- Members can tick a routine for the current scheduled day and see a streak of consecutive scheduled days completed.
- Editing a routine preserves streak history. Changing schedule or time re-arms reminders appropriately.
- Templates may help create common routines, but templates must remain generic and editable.

## Reminders and notifications

- Timed events remind one day before and 30 minutes before.
- Untimed items remind on the morning of the date.
- Routine reminders occur at the configured routine time on scheduled days.
- Notifications may use Web Push pop-ups and email. The product does not ring the phone like a call.
- Reminder state must be recorded so the same reminder is not sent repeatedly.
- If the backend is asleep or delayed, reminders should still be sent when it wakes if they are still relevant, without duplicate storms.

## Navigation and layout

- Bottom navigation includes Board, Shopping, Add, Menu, and Settings.
- Menu is family-only: how it works, family board photo, board members and photos, and share board/family code.
- Settings holds controls: phone notifications, Gmail/Calendar sync and disconnect, recovery email, comments or suggestions, privacy and terms, and log out.
- Every collapsible in Menu, Settings, Board, Shopping, Routines, and the start screen starts collapsed.
- The pre-login start screen stays small: short tagline, collapsed explanation, Create board / Log in choices, collapsed recovery, and collapsed privacy/terms.
- Header stays clean. Do not add decorative member initials or unrelated icons to the header.
- The Home Screen prompt uses `Add to Home Screen` wording and disappears when running as an installed/Home Screen app.
- Back navigation returns to the previous in-app screen before leaving the app.

## Privacy expectations

- A family code grants access to that family's board and must be shared only with intended members.
- Beta families create separate boards.
- Google sync is read-only.
- Synced board items are visible to board members; source email/calendar content beyond the extracted item is not shared.
- Feedback, recovery email, and reminder email must not include unrelated board data.
- Public docs and examples never contain real household data.

## Acceptance criteria

A product change is acceptable only when:

- The relevant flow works on a phone-sized screen and, where applicable, tablet/desktop.
- Collapsibles start collapsed.
- Exact titles and hosts survive extraction and editing.
- `Everyone` is used instead of guessing a member.
- Meaningful-only Gmail and real-coupon rules are covered by tests.
- Reminder timing is covered by tests.
- Shopping checkbox, bought cleanup, routine tick/streak, and edit flows are covered by tests.
- The live deployed flow is verified before the change is announced.
