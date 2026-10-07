import { clearSessionClientState, type Me } from "../shared/api/client";
import { ar } from "../shared/i18n/ar";
import { hasAnyGrant, routeGrants } from "./routePolicy";

const sessionCleanups = new Set<() => void>();
const protectedUrls = new Set<string>();
let eventSource: EventSource | null = null;
let notificationSound: HTMLAudioElement | null = null;

/** Future event, sound, form and download owners register their local cleanup here. */
export function registerSessionCleanup(cleanup: () => void): () => void {
  sessionCleanups.add(cleanup);
  return () => sessionCleanups.delete(cleanup);
}

export function trackProtectedDownloadUrl(url: string): () => void {
  protectedUrls.add(url);
  return () => protectedUrls.delete(url);
}

export function trackSessionEventSource(source: EventSource): void {
  eventSource?.close();
  eventSource = source;
}

export function trackNotificationSound(sound: HTMLAudioElement): void {
  notificationSound?.pause();
  notificationSound = sound;
}

export function clearSensitiveSessionState(): void {
  clearSessionClientState();
  eventSource?.close();
  eventSource = null;
  try {
    for (const key of Object.keys(sessionStorage)) {
      if (key.startsWith("rowad.events.lastSeen.")) sessionStorage.removeItem(key);
    }
  } catch { /* Private tab storage may be unavailable. */ }
  if (notificationSound) {
    notificationSound.pause();
    notificationSound.currentTime = 0;
  }
  notificationSound = null;
  for (const url of protectedUrls) URL.revokeObjectURL(url);
  protectedUrls.clear();
  for (const cleanup of sessionCleanups) {
    try { cleanup(); }
    catch { /* Continue clearing other sensitive owners after one fails. */ }
  }
}

export function hasGrant(me: Me | null, grant: string): boolean {
  return Boolean(me?.permissions.includes(grant));
}

export function canManageUsers(me: Me | null): boolean {
  return Boolean(me?.protectedManager && hasGrant(me, "users.manage"));
}

export function canManageRoles(me: Me | null): boolean {
  return Boolean(me?.protectedManager && hasGrant(me, "roles.manage"));
}

export type NavItem = { key: string; label: string; to?: string;
  available: boolean; reason?: string };

/** Presentation only. Each backend route still checks session, grants and record scope. */
export function navigationFor(me: Me): NavItem[] {
  const items: NavItem[] = [{ key: "home", label: ar.navigation.home, to: "/", available: true }];
  items.push({ key: "complaints", label: ar.navigation.complaints,
    to: "/complaints", available: true });
  if (hasAnyGrant(me.permissions, [...routeGrants.ordersRead, ...routeGrants.ordersCreate])) {
    const readable = hasAnyGrant(me.permissions, routeGrants.ordersRead);
    items.push({ key: "orders", label: hasGrant(me, "orders.read.all") ? ar.navigation.orders : ar.navigation.myOrders,
      to: readable ? "/orders" : "/orders/new", available: true });
  }
  if (hasAnyGrant(me.permissions, routeGrants.paymentTracking)) {
    items.push({ key: "paymentTracking", label: ar.navigation.paymentTracking,
      to: "/payment-tracking", available: true });
  }
  if (me.protectedManager && hasAnyGrant(me.permissions, routeGrants.orderReviews)) {
    items.push({ key: "review", label: ar.navigation.orderReviews,
      to: "/order-reviews", available: true });
  }
  if (hasAnyGrant(me.permissions, [...routeGrants.tasksRead, ...routeGrants.tasksCreate])) {
    const readable = hasAnyGrant(me.permissions, routeGrants.tasksRead);
    items.push({ key: "tasks", label: hasGrant(me, "tasks.read.all") ? ar.navigation.tasks : ar.navigation.myTasks,
      to: readable ? "/tasks" : "/tasks/new", available: true });
  }
  if (hasAnyGrant(me.permissions, routeGrants.reports)) items.push({ key: "reports",
    label: ar.navigation.reports, to: "/reports", available: true });
  if (hasAnyGrant(me.permissions, routeGrants.catalog)) items.push({ key: "catalog",
    label: ar.navigation.catalog, to: "/catalog", available: true });
  if (hasAnyGrant(me.permissions, routeGrants.company)) items.push({ key: "company",
    label: ar.navigation.companySettings, to: "/admin/company", available: true });
  if (me.protectedManager && hasAnyGrant(me.permissions, routeGrants.operations)) {
    items.push({ key: "operations", label: ar.navigation.systemStatus,
      to: "/admin/operations", available: true });
  }
  if (me.protectedManager && hasGrant(me, "audit.read")) {
    items.push({ key: "audit", label: ar.navigation.audit,
      to: "/admin/audit", available: true });
  }
  if (canManageUsers(me)) items.push({ key: "users", label: ar.navigation.users,
    to: "/admin/users", available: true });
  if (canManageRoles(me)) items.push({ key: "roles", label: ar.navigation.roles,
    to: "/admin/roles", available: true });
  return items;
}
