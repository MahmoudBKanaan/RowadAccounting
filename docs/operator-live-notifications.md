# Live updates and local sound: operator instructions

Each signed-in browser tab opens a local HTTPS event stream to the Rowad host.
The page refreshes only information the account may read. After a brief stream
failure, an active tab checks permitted views about every 15 seconds. A closed,
hidden or suspended tab cannot promise immediate visibility.

## Check sound on each PC

1. Sign in on the intended PC and open the Rowad tab.
2. New-task alerts for technicians and completion/failure alerts for task
   creators start enabled. Each alert lasts six seconds. Select **تجربة الصوت**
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
sound heard with the default task-alert setting. Inspect a technician's `/api/v1/events`
network response: it may contain only event ID, type, opaque entity ID and
version for permitted task events, never order details or financial amounts.
Test reset, deactivation and re-role while SSE is open; test an expired replay
cursor and a brief backend/LAN outage. Keep raw timing logs and screenshots in
the test evidence directory. NFR05 requires normal-LAN event visibility within
two seconds; test with the intended simultaneous users and host load.

This document records browser limits, not a measured LAN acceptance result.
The three local WAV files are packaged; test-only audio spies do not prove
audible output on the intended PCs.
