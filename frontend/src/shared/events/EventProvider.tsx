import { useCallback, useEffect, useRef } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { EventConnection } from "../../app/EventConnection";
import type { Me } from "../api/client";
import { mayRefetchQuery, shouldRefetchForEvent, shouldRefetchOnReady,
  type EventNotice } from "./eventQueryPolicy";
import { soundManager } from "../notifications/SoundManager";
import { getTask } from "../../features/tasks/taskApi";

/** Maps scoped SSE hints to scoped API reads; no event data becomes UI state. */
export function EventProvider({ me, onRevalidate }: { me: Me | null; onRevalidate: () => Promise<void> }) {
  const queries = useQueryClient();
  const viewer = useRef(me);
  viewer.current = me;
  const identity = me?.id;
  useEffect(() => { soundManager.setIdentity(me); }, [identity, me]);

  const refetchPermitted = useCallback(() => {
    const current = viewer.current;
    if (!current || current.id !== identity) return Promise.resolve();
    return queries.invalidateQueries({ predicate: (query) =>
      mayRefetchQuery(query.queryKey, current, query.state.data) });
  }, [identity, queries]);

  const onReady = useCallback(() => {
    const current = viewer.current;
    if (!current || current.id !== identity) return;
    // An active initial read already reaches the API. Keep completed and inactive
    // caches eligible for reconciliation, including after a stream reconnect.
    void queries.invalidateQueries({ predicate: (query) =>
      shouldRefetchOnReady(query.queryKey, current, query.state.fetchStatus,
        query.state.data) });
  }, [identity, queries]);
  const onPoll = useCallback(() => {
    const current = viewer.current;
    if (!current || current.id !== identity || document.hidden) return Promise.resolve();
    // Only mounted, authorized views make requests. Polling never reaches the
    // sound manager and never supplies business data directly to UI state.
    return queries.invalidateQueries({ predicate: (query) => query.isActive()
      && mayRefetchQuery(query.queryKey, current, query.state.data) });
  }, [identity, queries]);
  const onNotice = useCallback((notice: EventNotice, replayed: boolean) => {
    const current = viewer.current;
    if (!current || current.id !== identity) return;
    void queries.invalidateQueries({ predicate: (query) =>
      shouldRefetchForEvent(query.queryKey, current, notice, query.state.data) });
    const activeOrderId = /^\/orders\/([0-9a-f-]{36})$/i.exec(window.location.pathname)?.[1] ?? null;
    void soundManager.handleNotice(notice, replayed,
      async (taskId) => (await getTask(taskId)).createdBy, activeOrderId);
  }, [identity, queries]);

  const onBacklog = useCallback(() => { soundManager.summarizeBacklog(); }, []);

  return <EventConnection me={me} onRevalidate={onRevalidate} onReady={onReady} onPoll={onPoll}
    onGap={refetchPermitted} onBacklog={onBacklog} onNotice={onNotice} />;
}
