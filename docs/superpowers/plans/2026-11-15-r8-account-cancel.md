# R8 Account Cancellation / Identity Plan

Use the existing isolated `codex/r8-account-network` worktree, real9e product and ff0 production distribution. This continues Task3 of the account-network plan; it does not replace the full Goal. No public SMTP/deployment/store; no physical device. Original system credential must be empty, root remains bootstrap-only before product installation.

## Expected behavior derived from code

- AccountScreen Back while busy calls AccountController.cancel, invalidating generation and closing the in-flight call. A pending login must not become persisted authentication after Back.
- VaultViewModel.lock returns when app lock is OFF. Home cancellation/security assertions therefore use app lock ON with real Settings-created PIN and real system PIN authentication.
- Logout intentionally preserves local tokens and sync preference. Its case must preserve a local offline edit while preventing a cancelled cloud-list reply from reopening account/cloud UI.
- A second independent account must have distinct scope, password, nickname and encrypted cloud content. Its login must commit before releasing old A's reply; mere navigation to B's login form is insufficient.

## Implementation and evidence

1. Add a fixture-only independent enrollment client using real production email/start/verify/register and actual SMTP. Build v1 wraps and a public encrypted B snapshot with OpenSSL primitives; verify vectors and wrong scope/kind. No synthesized server success, product hooks or product-private reads. Record host-enrollment SMTP separately from native code deliveries.
2. Add a bounded case/sequence/event bridge under the independent driver's own private directory. A host gate receives a real upstream reply before notifying native UI. Native reports the required user action; only then host releases original reply and acknowledges. Gate timeout stays10sec and product network timeouts stay unchanged. Export only metadata/status/booleans, no mail code, password, root, recovery text, body, screenshot or full UI hierarchy.
3. Implement four native cases, resetting only owned product installs between cases:
   - Back during A key-bundle reply: empty/signed out before and after release/cold process; valid subsequent login/OTP works.
   - Back then B login: B authentication, decrypted token and sync commit precede A release; B-only state, different-PID persistence and both independent cloud snapshots remain correct.
   - Cloud list while sync OFF: make a local alias edit, hold real cloud snapshot, Back and logout, release; local alias/OTP persists, account remains signed out, cloud UI stays closed and cloud ciphertext/version unchanged.
   - Home with app lock ON: Settings UI creates known public test PIN, app-lock enable uses real PIN; hold A login reply, Home, release, wrong/cancelled return denied, correct PIN and cold PIN still show no login; legitimate retry works. Use UiCredentialLease for empty-original ownership/cleanup, never shell set-pin or authentication bypass.
4. Drive all cases against actual production fixture, independently read A/B ciphertext/version before and after, enforce mode-specific strict native proof and host ordering. Keep old-network/root/hold regressions and relevant full Python tests. Build a new independent driver; do not transfer old driver acceptance to it.
5. Independent read-only review, exact inputs/artifacts/failed probes and selected results, CI/runbook/current-state/acceptance updates, source+APK/backend/evidence export. Scope remains API30 targeted network reply timing; after-decode queued callbacks, other OS/lock combinations and remaining Goal items need separate evidence.
