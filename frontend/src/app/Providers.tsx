import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { BrowserRouter } from "react-router";
import type { ReactNode } from "react";
import { SessionProvider } from "./SessionProvider";

const queryClient = new QueryClient();

export function Providers({ children }: { children: ReactNode }) {
  return (
    <QueryClientProvider client={queryClient}>
      <SessionProvider><BrowserRouter>{children}</BrowserRouter></SessionProvider>
    </QueryClientProvider>
  );
}
