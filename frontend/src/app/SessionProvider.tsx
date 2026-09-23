import { createContext, useCallback, useContext, useEffect, useMemo,
  useRef, useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ApiError, apiRequest, changePassword as changePasswordApi,
  login as loginApi, logout as logoutApi, setUnauthorizedHandler, type Me } from "../shared/api/client";
import { clearSensitiveSessionState } from "./session";
import { clearCommandIntents } from "../shared/api/commands";
import { EventProvider } from "../shared/events/EventProvider";
import { soundManager } from "../shared/notifications/SoundManager";

type SessionStatus = "loading" | "guest" | "authenticated" | "unavailable";
type SessionContextValue = {
  status: SessionStatus;
  me: Me | null;
  logIn: (username: string, password: string) => Promise<void>;
  logOut: () => Promise<void>;
  changePassword: (current: string, replacement: string) => Promise<void>;
  refresh: () => Promise<void>;
};

const SessionContext = createContext<SessionContextValue | null>(null);

export function SessionProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<SessionStatus>("loading");
  const [me, setMe] = useState<Me | null>(null);
  const generation = useRef(0);
  const currentIdentity = useRef<string | null>(null);

  const clear = useCallback(() => {
    generation.current += 1;
    currentIdentity.current = null;
    setMe(null);
    setStatus("guest");
    queryClient.clear();
    clearCommandIntents();
    clearSensitiveSessionState();
    soundManager.reset();
  }, [queryClient]);

  const refresh = useCallback(async () => {
    const started = generation.current;
    try {
      const identity = await apiRequest<Me>("/api/v1/auth/me", { activity: "background" });
      if (started === generation.current) {
        if (currentIdentity.current !== null && currentIdentity.current !== identity.id) {
          // Another tab may have rotated the same-origin session to a
          // different account. Old cached rows and event position cannot stay.
          generation.current += 1;
          queryClient.clear();
          clearCommandIntents();
          clearSensitiveSessionState();
          soundManager.reset();
        }
        currentIdentity.current = identity.id;
        setMe(identity);
        setStatus("authenticated");
      }
    } catch (error) {
      if (started !== generation.current) return;
      if (error instanceof ApiError && error.status === 401) clear();
      else setStatus((current) => current === "loading" ? "unavailable" : current);
    }
  }, [clear, queryClient]);

  useEffect(() => {
    setUnauthorizedHandler(clear);
    void refresh();
    const onFocus = () => { void refresh(); };
    const onVisible = () => { if (!document.hidden) void refresh(); };
    window.addEventListener("focus", onFocus);
    document.addEventListener("visibilitychange", onVisible);
    // A background read does not extend the human inactivity window.
    const timer = window.setInterval(() => { void refresh(); }, 30_000);
    return () => {
      setUnauthorizedHandler(null);
      window.removeEventListener("focus", onFocus);
      document.removeEventListener("visibilitychange", onVisible);
      window.clearInterval(timer);
    };
  }, [clear, refresh]);

  const logIn = useCallback(async (username: string, password: string) => {
    const identity = await loginApi(username, password);
    generation.current += 1;
    queryClient.clear();
    clearCommandIntents();
    clearSensitiveSessionState();
    soundManager.reset();
    currentIdentity.current = identity.id;
    setMe(identity);
    setStatus("authenticated");
  }, [queryClient]);

  const logOut = useCallback(async () => {
    try { await logoutApi(); }
    catch (error) {
      if (error instanceof ApiError && error.status === 401) { clear(); return; }
      throw error;
    }
    clear();
  }, [clear]);

  const changePassword = useCallback(async (current: string, replacement: string) => {
    await changePasswordApi(current, replacement);
    clear();
  }, [clear]);

  const value = useMemo<SessionContextValue>(() => ({ status, me, logIn, logOut,
    changePassword, refresh }), [status, me, logIn, logOut, changePassword, refresh]);
  return <SessionContext.Provider value={value}>
    <EventProvider me={status === "authenticated" ? me : null} />
    {children}
  </SessionContext.Provider>;
}

export function useSession(): SessionContextValue {
  const value = useContext(SessionContext);
  if (!value) throw new Error("SessionProvider is required");
  return value;
}
