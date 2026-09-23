import { useSyncExternalStore } from "react";

export type EventTransport = "inactive" | "connecting" | "reconnecting" | "polling" | "live";

let state: EventTransport = "inactive";
const listeners = new Set<() => void>();

export function eventTransport(): EventTransport { return state; }
export function setEventTransport(next: EventTransport): void {
  if (state === next) return;
  state = next;
  listeners.forEach((listener) => listener());
}
export function useEventTransport(): EventTransport {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  }, eventTransport, () => "inactive");
}
