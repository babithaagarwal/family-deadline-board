# Deployment & Sharing Plan

## Goal
A public link other families can open, create their own board, and invite
members with a code. Each family's data is separate.

## Stack
- Frontend: React + TypeScript PWA, hosted on Vercel/Netlify (free tier to start)
- Backend: Spring Boot on GCP Cloud Run or Render (small monthly cost)
- Database: Postgres (Neon/Supabase free tier to start)
- Images: object storage (GCS/S3), deletable, auto-delete option
- AI extraction: vision LLM API, server-side only, key never in frontend
- Auth: email magic link or Google sign-in; family invite code/link
- Notifications: web push + email fallback (day-before + 30 minutes before)

## Build order
1. Repo + CI: GitHub repo under babithaagarwal, README, .gitignore
2. Backend: family/member/item tables, REST CRUD, invite code join
3. Frontend PWA: board, add, confirm, item, family screens (from prototype)
4. Extraction endpoint: image/text -> schema JSON -> confirm screen
5. Auth + per-family data isolation (test: family A cannot see family B)
6. Deploy backend + frontend, custom domain later
7. Beta: 10 families (TAM + school parents), watch week-2 second notice

## Privacy guardrails
- Kids: first names/nicknames only, no birthdates in v1
- Source images deletable; delete-my-family-data button
- No ads, no selling data; disclose AI image processing before first upload
- Secrets in env vars / secret manager only, never in git

## Costs to start
Hosting + DB free tiers; AI extraction pay-per-use (cents per notice).
Domain ~$12/year when ready. No app-store fees for PWA.
