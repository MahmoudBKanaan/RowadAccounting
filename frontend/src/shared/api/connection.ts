import { useSyncExternalStore } from "react";

export type ConnectionState = "checking" | "online" | "offline" | "maintenance" | "degraded";

let state: ConnectionState = "checking";
const listeners = new Set<() => void>();

function setState(next: ConnectionState) {
  if (state === next) return;
  state = next;
  listeners.forEach((listener) => listener());
}

export function connectionState(): ConnectionState { return state; }
export function mutationAvailable(): boolean { return state === "online"; }
export function observeConnection(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
export function useConnectionState(): ConnectionState {
  return useSyncExternalStore(observeConnection, connectionState, () => "checking");
}

/** Only an authenticated /auth/me response can clear a known maintenance state. */
export function reportIdentityAvailability(maintenanceActive: boolean): void {
  setState(maintenanceActive ? "maintenance" : "online");
}

export function reportApiResponse(status: number, code?: string): void {
  if (status === 503 && code === "LOCAL_MAINTENANCE") setState("maintenance");
  else if (status >= 500) setState("degraded");
  else if (state === "offline" || state === "checking" || state === "degraded") setState("online");
}

export function reportNetworkFailure(): void { setState("offline"); }
export function resetConnectionState(): void { setState("checking"); }
