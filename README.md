# AICC Event Management System

This project models how a customer submits an inquiry and how an AICC coordinator checks venue availability, sends a proposal, and reserves a venue. It also demonstrates a proposed event organization workflow with vendor selection, offers, reassignment, and operational tasks.

Venue rental is the current AICC activity reported to the team. Event organization was described as a possible future direction. The steps in this application are the team's proposed workflow. AICC's booking approvals, departmental handoffs, and rules for honoring client vendor preferences still need stakeholder validation.

## Run locally

The frontend is a React/Vite application in `src/`. The Spring Boot API is in `event-backend/`. Use Java 21, Maven, Node.js and npm. For a persistent local installation, use a MySQL database dedicated to the app.

Set the following in PowerShell from the repository root, using your local database settings:

```powershell
cd event-backend
$env:SPRING_DATASOURCE_URL = 'jdbc:mysql://localhost:3306/aicc_events'
$env:SPRING_DATASOURCE_USERNAME = 'your-local-user'
$env:SPRING_DATASOURCE_PASSWORD = 'your-local-password'
$env:JWT_SECRET = 'replace-with-a-random-secret-at-least-32-bytes'
$env:APP_EMAIL_ENABLED = 'false'
mvn.cmd spring-boot:run
```

In another PowerShell terminal at the repository root:

```powershell
npm.cmd ci
npm.cmd run dev
```

Open [the app](http://localhost:5173) or [the API reference](http://localhost:8080/swagger-ui/index.html). The frontend uses `http://localhost:8080/api/v1` by default. Set `VITE_API_URL` before starting Vite to use a different API.

For a repeatable demo with disposable data, use the isolated browser setup in the [testing guide](event-backend/TESTING.md).

## Local workflow email

Local email is disabled by the run instructions above, so notifications are recorded as disabled rather than delivered. To test real delivery, Resend is the recommended option because it sends over HTTPS and does not require local SMTP/network configuration. Set these backend environment variables before starting Spring Boot:

```powershell
$env:RESEND_API_KEY = 're_...'
$env:APP_EMAIL_FROM = 'AICC <notifications@your-verified-domain.example>'
$env:APP_EMAIL_ENABLED = 'true'
$env:APP_EMAIL_PUBLIC_TEST_ENABLED = 'true'
$env:APP_FRONTEND_URL = 'http://localhost:5173'
```

Without a verified domain, Resend can still send from `onboarding@resend.dev`, but only to the email address that owns the Resend account. For local testing, set `APP_EMAIL_RECIPIENT_OVERRIDE` to that address: every workflow email is then redirected there, while password reset, account setup and email verification emails still go to their real owner. Remove the override when you finish testing.

The public landing-page email test is for local development; leave `APP_EMAIL_PUBLIC_TEST_ENABLED` unset or false in deployed environments. The sender domain must be verified with Resend. Keep the API key on the backend; do not put it in a frontend `.env` file. To use SMTP instead, leave `RESEND_API_KEY` unset and configure `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, and `APP_EMAIL_FROM` with your provider's SMTP credentials and an accepted sender address.

## Fayda sandbox verification

Fayda verification is optional during vendor application. Applicants can verify through the sandbox before submission; admins see whether it was completed in the application review queue. The check is not a Fayda-number input. After approval, the vendor dashboard carries forward the verified status. Configure these backend variables to enable it:

- `FAYDA_CLIENT_ID`: sandbox client ID.
- `FAYDA_PRIVATE_JWK`: standard Base64-encoded JSON for the sandbox client's RSA private JWK.
- `FAYDA_REDIRECT_URI`: the exact callback URL registered with Fayda, normally `http://localhost:5173/vendor/fayda/callback` for local development.

- `FAYDA_TICKET_KEY` (recommended): Base64 of 32 random bytes, for example from `openssl rand -base64 32`. It protects each verification attempt; without it, a backend restart while someone is on Fayda's page makes their check fail.

The public sandbox signs ID tokens with issuer `https://esignet.ida.fayda.et/v1/esignet`, which the backend uses as its default. For an assigned partner environment, use the exact issuer and signing-key endpoint specified by Fayda. Keep the client key on the backend and out of Git. Applications store only the verification completion time.

For a local demo with [Fayda's published sandbox Test Client 1](https://partner.fayda.et/docs), put the client ID and Base64 JWK in the ignored `event-backend/.env.fayda.demo` file and set `FAYDA_REDIRECT_URI=http://localhost:3000/callback`. Start Spring Boot from `event-backend` with `SPRING_CONFIG_IMPORT=optional:file:./.env.fayda.demo[.properties]`, `APP_FRONTEND_URL=http://localhost:3000`, and `CORS_ALLOWED_ORIGINS=http://localhost:3000`. Run the frontend with `npm run dev -- --port 3000 --strictPort`. Use a published test identity from the sandbox docs for the browser check. Test Client 1's private key is public, so never use it on a deployed server; register your own client for deployment.

Run `npm run check:demo` to exercise all four role logins and both real Fayda start endpoints against the local backend. Set `AICC_API_ROOT` if the backend is on a different local port and `APP_FRONTEND_URL` if using a different registered callback origin. Complete and submit one fresh demo application through Fayda and set `AICC_DEMO_FAYDA_APPLICATION_EMAIL` to its address so the check can confirm AICC saved the verification. For the live mail check, set `AICC_DEMO_EMAIL` to a consenting recipient on an active demo account and enable `APP_EMAIL_PUBLIC_TEST_ENABLED` on the local backend along with the working Resend or SMTP settings. Confirm receipt in the test inbox or the provider's delivery log.

### Fayda sandbox assignment eligibility

Fayda sandbox verification is optional by default. To require it for new vendor work in a demo environment, configure the Fayda sandbox client (`FAYDA_CLIENT_ID`, `FAYDA_PRIVATE_JWK`, and `FAYDA_REDIRECT_URI`) and set `VENDOR_IDENTITY_VERIFICATION_REQUIRED=true` before starting the API. Use a vendor account with no prior sandbox check to demonstrate the restriction. The Vendor Portal offers the check, the admin vendor directory shows the result, and the coordinator's vendor decision preview explains the exclusion. The recorded check represents a sandbox test identity.

## Deployed workflow email

On Render, set `RESEND_API_KEY` to a Resend API key, `APP_EMAIL_FROM` to an address on your verified sending domain, and `APP_EMAIL_ENABLED=true` to enable delivery on the defense profile. Set `APP_FRONTEND_URL` to the deployed frontend so workflow email links open the right workspace. Resend sends through HTTPS. For SMTP environments, leave the Resend key unset and configure `SPRING_MAIL_USERNAME` and `SPRING_MAIL_PASSWORD` for your SMTP server.

Accounts that an administrator creates (coordinators and directly added vendors) receive a setup email with their username and a single-use link to choose their own password. The link expires after 30 minutes; after that, Forgot password on the sign-in page sends a new one. Each person can turn workflow notification emails off from the account menu; their in-app notifications continue, and account security emails are always sent.

The admin email log records delivery attempts and whether the mail provider accepted them. Use accounts with real inboxes to verify delivery.
