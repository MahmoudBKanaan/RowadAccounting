import { useEffect } from "react";
import { ApiError, apiRequest, type Me } from "../shared/api/client";
import type { EventNotice } from "../shared/events/eventQueryPolicy";
import { setEventTransport } from "../shared/events/eventTransport";
import { registerSessionCleanup, trackSessionEventSource } from "./session";

type ReplayGap = { reason: string; resumeAfter: number };
type Ready = { highWater: number };
type Props = { me: Me | null; onReady: () => void; onPoll: () => Promise<void>;
  onGap: () => Promise<void>; onBacklog: () => void;
  onNotice: (notice: EventNotice, replayed: boolean) => void };

/** One authenticated SSE connection per tab; the ID is delivery state, never a credential. */
export function EventConnection({ me, onReady, onPoll, onGap, onBacklog, onNotice }: Props) {
  const userId = me?.id;
  const permissionSignature = me?.permissions.join("|") ?? "";
  const canReadEvents = Boolean(me?.permissions.some((permission) =>
    permission === "orders.read.own" || permission === "orders.read.all"
      || permission === "tasks.read.own" || permission === "tasks.read.all"));
  useEffect(() => {
    if (!userId || me?.mustChangePassword || !canReadEvents) {
      setEventTransport("inactive");
      return;
    }
    const key = `rowad.events.lastSeen.${userId}`;
    let stopped = false;
    let source: EventSource | null = null;
    let timer: number | undefined;
    let pollTimer: number | undefined;
    let pollInFlight = false;
    let failures = 0;
    let retry = 0;
    let replayCeiling = Number.MAX_SAFE_INTEGER;
    let backlogSummarized = false;
    setEventTransport("connecting");
    const poll = async () => {
      if (stopped || pollTimer === undefined || pollInFlight || document.hidden) return;
      pollInFlight = true;
      try { await onPoll(); }
      catch { /* The next bounded poll or SSE reconnect will retry. */ }
      finally { pollInFlight = false; }
    };
    const stopPolling = () => {
      if (pollTimer !== undefined) window.clearInterval(pollTimer);
      pollTimer = undefined;
    };
    const onVisible = () => { if (!document.hidden) void poll(); };
    const startPolling = () => {
      if (pollTimer !== undefined) return;
      setEventTransport("polling");
      pollTimer = window.setInterval(() => { void poll(); }, 15_000);
      void poll();
    };
    const readCursor = () => {
      try {
        const value = sessionStorage.getItem(key);
        return value && /^[0-9]{1,19}$/.test(value) ? value : null;
      } catch { return null; }
    };
    const saveCursor = (value: number) => {
      if (!Number.isSafeInteger(value) || value < 0) return;
      try {
        const current = readCursor();
        if (current !== null && Number(current) >= value) return;
        sessionStorage.setItem(key, String(value));
      }
      catch { /* Private storage may be unavailable; this tab still refetches. */ }
    };
    const stop = () => {
      stopped = true;
      if (timer !== undefined) window.clearTimeout(timer);
      stopPolling();
      document.removeEventListener("visibilitychange", onVisible);
      source?.close();
      source = null;
      setEventTransport("inactive");
    };
    const reconnect = async () => {
      if (stopped) return;
      // Background identity reads do not renew human inactivity; a 401 clears
      // the whole session and prevents another protected stream opening.
      try {
        await apiRequest<Me>("/api/v1/auth/me", { activity: "background" });
        // A temporary 503 or network outage says nothing about the cursor.
        // Preserve it so the server can replay notices committed during the gap.
      }
      catch (error) {
        if (error instanceof ApiError && error.status === 401) return;
        // A network outage is retried with bounded backoff.
      }
      if (stopped) return;
      connect();
    };
    const connect = () => {
      if (stopped) return;
      const cursor = readCursor();
      const current = new EventSource(`/api/v1/events${cursor ? `?after=${encodeURIComponent(cursor)}` : ""}`);
      replayCeiling = Number.MAX_SAFE_INTEGER;
      backlogSummarized = false;
      source = current;
      trackSessionEventSource(current);
      current.addEventListener("ready", (event) => {
        if (stopped || source !== current) return;
        stopPolling();
        failures = 0;
        setEventTransport("live");
        try {
          const ready = JSON.parse((event as MessageEvent).data) as Ready;
          if (Number.isSafeInteger(ready.highWater) && ready.highWater >= 0) {
            replayCeiling = ready.highWater;
          }
        } catch { /* Unknown ready payload suppresses sound, not refetch. */ }
        retry = 0;
        // Also reconcile the authorized views after a network gap or a tab reload.
        onReady();
      });
      current.addEventListener("replay-gap", (event) => {
        if (stopped || source !== current) return;
        try {
          const gap = JSON.parse((event as MessageEvent).data) as ReplayGap;
          if (gap.reason === "RETENTION_EXPIRED") {
            if (!backlogSummarized) { backlogSummarized = true; onBacklog(); }
            void onGap().then(() => saveCursor(gap.resumeAfter));
          }
        } catch { onReady(); }
      });
      current.addEventListener("change", (event) => {
        if (stopped || source !== current) return;
        try {
          const notice = JSON.parse((event as MessageEvent).data) as EventNotice;
          if (!Number.isSafeInteger(notice.eventId) || notice.eventId < 0) return;
          saveCursor(notice.eventId);
          const replayed = notice.eventId <= replayCeiling;
          if (replayed && !backlogSummarized) {
            backlogSummarized = true;
            onBacklog();
          }
          // Payloads are hints only; the API reauthorizes every refetch.
          onNotice(notice, replayed);
        } catch { onReady(); }
      });
      current.onerror = () => {
        if (stopped || source !== current) return;
        current.close();
        source = null;
        failures += 1;
        if (failures >= 2) startPolling();
        else setEventTransport("reconnecting");
        const delay = Math.min(15_000, 1000 * 2 ** Math.min(retry++, 4));
        timer = window.setTimeout(() => { void reconnect(); }, delay);
      };
    };
    const unregister = registerSessionCleanup(() => {
      stop();
      try { sessionStorage.removeItem(key); } catch { /* Storage unavailable. */ }
    });
    document.addEventListener("visibilitychange", onVisible);
    connect();
    return () => { unregister(); stop(); };
  }, [userId, me?.mustChangePassword, permissionSignature, canReadEvents,
    onReady, onPoll, onGap, onBacklog, onNotice]);
  return null;
}
