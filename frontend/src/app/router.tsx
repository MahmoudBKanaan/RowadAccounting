import { Link, Navigate, Route, Routes } from "react-router";
import { UsersPage } from "../features/admin/users/UsersPage";
import { RolesPage } from "../features/admin/roles/RolesPage";
import { AccountPage, ForcedChangePage } from "../features/auth/AccountPage";
import { LoginPage } from "../features/auth/LoginPage";
import { DashboardPage } from "../features/dashboard/DashboardPage";
import { CatalogList } from "../features/catalog/CatalogList";
import { OrderPreviewPage } from "../features/orders/OrderPreviewPage";
import { OrderEditor } from "../features/orders/OrderEditor";
import { NewOrderPage } from "../features/orders/NewOrderPage";
import { OrderDetailPage } from "../features/orders/OrderDetailPage";
import { OrdersPage } from "../features/orders/OrdersPage";
import { PaymentTrackingPage } from "../features/orders/PaymentTrackingPage";
import { OrderReviewsPage } from "../features/orders/OrderReviewsPage";
import { CompanyPage } from "../features/company/CompanyPage";
import { OperationsPage } from "../features/operations/OperationsPage";
import { AuditPage } from "../features/audit/AuditPage";
import { ReportDetailPage, ReportsPage } from "../features/reports/ReportPages";
import { ar } from "../shared/i18n/ar";
import { TaskDetailPage } from "../features/tasks/TaskDetailPage";
import { TaskEditor } from "../features/tasks/TaskEditor";
import { TasksPage } from "../features/tasks/TasksPage";
import { Layout } from "./Layout";
import { ComplaintsPage } from "../features/complaints/ComplaintsPage";
import { routeGrants } from "./routePolicy";
import { ForcedPasswordRoute, GuestRoute, RequireSession } from "./routeGuards";

function NotFoundPage() {
  return <section className="not-found" aria-labelledby="not-found-title">
    <p className="eyebrow">صفحة غير متاحة</p><h1 id="not-found-title">لم نعثر على هذه الصفحة</h1>
    <p>قد يكون الرابط غير صحيح، أو أن هذه الوظيفة لم تُفعّل بعد.</p>
    <Link to="/" className="text-link">العودة إلى الرئيسية</Link>
  </section>;
}

/** All paths exist, but pending pages make no business API request. */
export function App() {
  return <Routes>
    <Route path="/login" element={<GuestRoute><LoginPage /></GuestRoute>} />
    <Route path="/change-password" element={<ForcedPasswordRoute><ForcedChangePage /></ForcedPasswordRoute>} />
    <Route element={<RequireSession><Layout /></RequireSession>}>
      <Route index element={<DashboardPage />} />
      <Route path="account" element={<AccountPage />} />
      <Route path="complaints" element={<ComplaintsPage />} />

      <Route path="orders" element={<RequireSession anyGrant={routeGrants.ordersRead}>
        <OrdersPage />
      </RequireSession>} />
      <Route path="payment-tracking" element={<RequireSession grant="orders.read.all">
        <PaymentTrackingPage />
      </RequireSession>} />
      <Route path="order-reviews" element={<RequireSession anyGrant={routeGrants.orderReviews} protectedManager>
        <OrderReviewsPage />
      </RequireSession>} />
      <Route path="orders/reviews" element={<Navigate to="/order-reviews" replace />} />
      <Route path="orders/new" element={<RequireSession anyGrant={[...routeGrants.ordersCreate, "payments.confirm"]}>
        <NewOrderPage />
      </RequireSession>} />
      <Route path="orders/preview" element={<RequireSession anyGrant={routeGrants.ordersCreate}>
        <OrderPreviewPage />
      </RequireSession>} />
      <Route path="orders/:id" element={<RequireSession anyGrant={routeGrants.ordersRead}>
        <OrderDetailPage />
      </RequireSession>} />
      <Route path="orders/:id/edit" element={<RequireSession anyGrant={routeGrants.ordersEdit}>
        <OrderEditor />
      </RequireSession>} />

      <Route path="tasks" element={<RequireSession anyGrant={routeGrants.tasksRead}>
        <TasksPage />
      </RequireSession>} />
      <Route path="tasks/new" element={<RequireSession anyGrant={routeGrants.tasksCreate}>
        <TaskEditor />
      </RequireSession>} />
      <Route path="tasks/:id" element={<RequireSession anyGrant={routeGrants.tasksRead}>
        <TaskDetailPage />
      </RequireSession>} />
      <Route path="tasks/:id/edit" element={<RequireSession anyGrant={routeGrants.tasksEdit}>
        <TaskEditor />
      </RequireSession>} />

      <Route path="reports" element={<RequireSession anyGrant={routeGrants.reports}>
        <ReportsPage />
      </RequireSession>} />
      <Route path="reports/:type" element={<RequireSession anyGrant={routeGrants.reports}>
        <ReportDetailPage />
      </RequireSession>} />
      <Route path="catalog" element={<RequireSession anyGrant={routeGrants.catalog}>
        <CatalogList />
      </RequireSession>} />
      <Route path="admin/company" element={<RequireSession anyGrant={routeGrants.company}>
        <CompanyPage />
      </RequireSession>} />
      <Route path="admin/operations" element={<RequireSession grant="operations.read" protectedManager>
        <OperationsPage />
      </RequireSession>} />
      <Route path="admin/audit" element={<RequireSession grant="audit.read" protectedManager>
        <AuditPage />
      </RequireSession>} />

      <Route path="admin/users" element={<RequireSession grant="users.manage" protectedManager>
        <UsersPage /></RequireSession>} />
      <Route path="admin/roles" element={<RequireSession grant="roles.manage" protectedManager>
        <RolesPage /></RequireSession>} />
      <Route path="*" element={<NotFoundPage />} />
    </Route>
  </Routes>;
}
