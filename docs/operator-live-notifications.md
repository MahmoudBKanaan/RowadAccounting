# Live updates and local sound: operator instructions

Each signed-in browser tab opens a local HTTPS event stream to the Rowad host.
The page refreshes only information the account may read. After a brief stream
failure, an active tab checks permitted views about every 15 seconds. A closed,
hidden or suspended tab cannot promise immediate visibility.

## Current transport qualification (instruction107)

Disposable independent cashier, designer and manager browser sessions passed
delivery, replay/gap reconciliation and fallback recovery through the production
Nginx configuration. Heartbeat comments arrive about every20seconds. A healthy
stream can remain open beyond90seconds;90seconds without upstream bytes reaches
the proxy read timeout. The app retries with bounded backoff, then polls active
authorized views about every15seconds after repeated failures. SSE ready stops
fallback polling and refetches current views. Historical replay is a hint to
read current state, not a new transaction or a burst of old alert sounds.

Cold document rendering previously delayed SSE on the shared scheduler; its
delivery now has a separate bounded worker. This does not add installment events
or change optional item204. See [measured qualification](sse-transport-verification.txt).
The actual multi-PC LAN/load and audible speaker acceptance remain NOT RUN.

## Current event/session security qualification (instruction108)

The disposable production-proxy checks close event streams and clear private
query caches, event cursors and sound state after expiry, revoked roles/grants,
logout and account changes. Reconnect applies the complete identity refresh
before opening another stream; old replay-gap work cannot restore a cursor.
Heartbeat, identity checks and background polling do not renew the60minute human
idle limit; the12hour absolute login limit still applies. Open SSE detects those
deadlines without human interaction. Focus/visibility and the30second identity
check also refresh access. A disconnected browser cannot learn a remote change
instantaneously; API reads and new event connections always reauthorize.
See [measured scope and limits](event-authorization-verification.txt). Installed
LAN/load and actual elapsed-hour acceptance remain NOT RUN.

## Check sound on each PC

1. Sign in on the intended PC and open the Rowad tab.
2. Sound starts inactive in each signed-in tab. Select **تفعيل التنبيهات الصوتية**
   in Account settings. Technicians can then hear new-task alerts; task creators
   can hear their own completion/failure alerts. Each bundled alert lasts ten
   seconds. Select **تجربة الصوت**
   in Account settings and listen at the intended speaker or headset. Browser
   permission and device volume are local to that PC and browser session.
3. If the page reports blocked playback, interact with the page and select
   **تفعيل التنبيهات الصوتية** again. Confirm the tab, browser and operating-system
   mixer are not muted. The app cannot bypass a browser's autoplay policy.
4. Keep the tab open and visible for prompt sound. Browsers can throttle or
   suspend background tabs, and sound is unavailable while the browser is
   closed, the PC sleeps, the tab is muted, the user is logged out or the LAN
   connection is lost. Visual task/order state must be checked after returning.

Technicians receive new-task sounds only when tasks are created, not on later
task state changes. Task creators receive their own completion/failure sounds.
Cashiers and managers can opt in to relevant
payment/refund sound for an open order. Reconnected backlog is summarized and
does not replay a burst of old sounds. Sound is an aid to an open local browser,
not a guaranteed alarm or a cloud push service.

Non-final installments return updated totals to the payer but emit no durable
payment event. Payment tracking polls every 15 seconds as normal behavior,
including while SSE is healthy. Final payment emits ORDER_PAID and prompts
authorized queries to refresh. The 15-second timer is a foreground tracking-page
interval, not a hard maximum or a refresh rule for every open detail/report.
Hidden, suspended, disconnected or expired sessions may take longer. Use
**تحديث القائمة** when the current tracking balances are needed immediately.
See `docs/payment-freshness-verification.txt` for measured two-browser evidence.

## If updates stop

- Check the page's Arabic connection status. An SSE outage can switch active
  permitted views to polling; it does not confirm or undo a business command.
- Check the host's HTTPS health and LAN connection. After reconnection, refresh
  the relevant list or detail page and verify the authoritative server state.
- For an uncertain payment/refund or other mutation, use the displayed
  same-key result check. Do not submit a new financial declaration merely
  because a response was lost. Follow `docs/financial-mistakes.txt` if the
  result remains uncertain.
- Password reset, account deactivation, role change, logout or session expiry
  ends the existing event stream. Sign in again with currently permitted roles.

## Acceptance run on actual LAN PCs

Record the host address/certificate, client PC/browser/version, wired or Wi-Fi
connection, operator, date and local clock offset. From separate client PCs,
create, claim, complete and fail tasks; issue, pay and refund an order. Record
the command acknowledgement and first permitted visual event times, plus any
sound heard with task alerts explicitly activated. Inspect a technician's `/api/v1/events`
network response: it may contain only event ID, type, opaque entity ID and
version for permitted task events, never order details or financial amounts.
Test reset, deactivation and re-role while SSE is open; test an expired replay
cursor and a brief backend/LAN outage. Keep raw timing logs and screenshots in
the test evidence directory. NFR05 requires normal-LAN event visibility within
two seconds for events the implementation actually emits; test with the
intended simultaneous users and host load. Non-final installments emit no event
and are explicitly outside that benchmark. Their normal cross-client tracking
freshness comes from the 15-second poll; faster installment events are optional
scope, not a missing mandatory feature.

This document records browser limits, not a measured LAN acceptance result.
The three local WAV files are packaged; test-only audio spies do not prove
audible output on the intended PCs.

Instruction109 verification: the reviewed rebuilt candidate passed eight scoped
native-media/browser/API cases. All three local alert names intentionally serve
the same ten-second alarm. Activation and financial opt-in remain in the current
signed-in tab's memory: navigation/reconnect retain them; reload, a new tab and
logout/login start inactive. There is no saved sound preference across logins.
Without activation or with blocked playback, use the visible task rows/details
and connection status; sound is never required to perform authorized work.
Reconnection backlog text is visible in the Account sound section and old events
stay silent. Native playback/decoding passed in headless Chromium; actual local
speakers/headsets, OS/browser muting and installed-PC acceptance remain NOT RUN.
See audio-notifications-verification.txt for the genuine autoplay test and the
separately labelled blocked-playback error injection.

Instruction110: connection recovery never submits pending business commands
automatically. Mounted order/task/complaint forms retain unsaved work through
failed background reads. Newer server versions and current locks disable Save;
explicitly loading the latest version replaces local text/files. Verify before
choosing it. Reconnect may refresh reads/previews; it does not queue a save.
For an uncertain financial response, use the existing explicit reconciliation
with the original key/body. A stale result can describe the original installment
while current balances include another cashier's later work. Never blindly create
a new payment because a response was lost. If reload/closure lost the pending key,
stop and reconcile saved records and external payment evidence first. Uncertain
non-keyed edits require inspecting the saved order/task before a new edit.
Drafts and pending financial intents are not durable across reload/closure/logout;
account/session changes clear private state. See network-recovery-verification.txt
for the12 scoped scenarios and physical LAN/full release limits.
