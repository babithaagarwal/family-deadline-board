# Family Deadline Board

Family-shared deadline board: screenshot/photo/paste a school notice, bill,
appointment or coupon -> AI extracts the deadline sorted by person ->
confirm -> shared Today/This week board with reminders.

## Structure
- `frontend/` React + TypeScript PWA (installable, no app store)
- `backend/` Java Spring Boot REST API + Postgres
- `docs/` architecture, deployment, privacy notes

## Run locally (once scaffolded)
- Backend: `cd backend && ./mvnw spring-boot:run`
- Frontend: `cd frontend && npm install && npm run dev`
