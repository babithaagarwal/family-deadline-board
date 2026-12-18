# Fixing the email-sender limit (do after thorough testing)

## Current limit
Recovery emails send from `onboarding@resend.dev` (Resend test sender).
That sender only delivers to the Resend account owner's email
(lr.babitha@gmail.com). Other families' recovery emails will not arrive
until a custom domain is verified. Verified working for the owner
on Dec 18, 2026.

## Fix: verify a custom sending domain in Resend
1. Buy a domain (~$10-15/year), e.g. familydeadlineboard.com or a
   shorter brand name. Bonus: point the app at it instead of vercel.app.
2. Resend dashboard -> Domains -> Add domain.
3. Add the DNS records Resend shows (SPF + DKIM TXT/CNAME records)
   at the domain registrar / DNS host.
4. Wait for Resend to show the domain as Verified (usually minutes).
5. Render -> Web Service family-deadline-board-api -> Environment:
   set MAIL_FROM to an address on the domain, e.g.
   Family Deadline Board <hello@yourdomain.com>
   (RESEND_API_KEY is already set; do not commit it to git.)
6. Save env vars; Render redeploys automatically.
7. Test: create a test family with a NON-owner recovery email,
   use "Forgot your code?", confirm the code email arrives.
8. Optional: in Vercel, add the domain to the frontend project so the
   app lives at yourdomain.com / app.yourdomain.com.

## Notes
- No code change needed: backend reads MAIL_FROM and RESEND_API_KEY
  from environment variables (see RecoveryMailService).
- Free Resend tier is enough for beta recovery emails.
- Also before beta: Render free database expires Jan 17, 2027;
  migrate/upgrade before then if families are using the app.
