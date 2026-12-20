# AICC defense rehearsal

All `[Defense]` records are fictional. The seed targets the migrated MySQL `aicc_defense` schema. It adds scenarios and leaves their outcomes in place when rerun.

## Load the rehearsal data

1. Check out this branch of AICC.
2. Start the backend once with the `defense` profile and `APP_EMAIL_ENABLED=false`. This runs Flyway and sets the defense role passwords.
3. Connect to `aicc_defense` as the dedicated defense database user. Run `scripts/defense-rehearsal-seed.sql` in MySQL Workbench or with the MySQL client's `SOURCE` command. The script prints the scenario names, inquiry IDs, event IDs, and vendor review and workload counts.

## Open the scenario for each demo step

| Show | Open | Sign in as |
|---|---|---|
| Proposal preparation with venue and vendor preferences | Meron and Dawit wedding reception | `test_coordinator` |
| Quote and client decision from a notification | Selam and Samuel wedding dinner | `test_client1` |
| Contract awaiting signatures | Liya and Henok wedding reception | `test_client1` and `test_coordinator` |
| Receipt review with a synthetic PDF and active venue hold | Hiwot and Elias wedding banquet | `test_coordinator` |
| Vendor ranking, pending offer, checklist, and open delivery issue | Saron and Nathan wedding reception | `test_coordinator` |
| Respond to the pending AV offer | Cedarline Event Audio offer for Saron and Nathan | `defense_cedar_av` with the configured defense vendor password |

For the ranking demo, open **AV** in the Saron and Nathan event's vendor decision view. Cedarline has the pending offer. Rippleframe has two completed reviews and no active workload. Atlas Loom has two five-star reviews and two active commitments on other dates. Luma Bridge has no reviews. Horizon Relay has a booked date during the event and Signal Grove has expired insurance. Browse the candidate details and the exclusions before responding to the offer. A decline exercises the existing backup selection workflow.

## Rehearse Resend delivery separately

The seed creates in-app notifications as records. Send a fresh proposal or revision in the app to exercise the automatic email path after configuring the backend:

| Setting | Value |
|---|---|
| `APP_EMAIL_ENABLED` | `true` |
| `RESEND_API_KEY` | Your Resend sending key, set in the backend environment |
| `APP_EMAIL_FROM` | A sender address on your verified Resend domain |
| `APP_EMAIL_RECIPIENT_OVERRIDE` | `delivered@resend.dev` for a provider test, or a demo inbox you control |
| `APP_FRONTEND_URL` | The frontend URL used for the link in the email |

Restart the backend with these settings and send the fresh proposal or revision. Check **Email delivery status** in the admin dashboard and the message in Resend. The app's `ACCEPTED_BY_MAIL_SERVER` log means the provider accepted the request. Resend records the subsequent delivery outcome. [Resend Email API](https://resend.com/features/email-api) · [Resend test recipient example](https://github.com/resend/resend-cli#resend-emails-send)

The backend renders its own HTML and plain-text workflow templates and supplies both to Resend.

## Rehearse forgot password

Use a dedicated test account with an inbox you control. Open **Forgot your password?** from sign-in, request a link, then use the link to set and confirm a new password. Password-reset and password-change emails go to the account address even when the demo workflow recipient override is set. The seeded accounts use fictional email addresses. Email delivery must be enabled for the real test account to receive the link.
