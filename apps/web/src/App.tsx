import { Navigate, Route, Routes } from 'react-router-dom';
import { AccountPage } from './features/account/AccountPage';
import { AlertsPage } from './features/alerts/AlertsPage';
import { RequireAuth, RequireRole } from './features/auth/AuthGuards';
import { LoginPage } from './features/auth/LoginPage';
import { BatchesPage, InventoryPage, PricingPage, ProductsPage } from './features/catalog/CatalogPages';
import { CustomerReportsPage } from './features/customer-reports/CustomerReportsPage';
import { DashboardPage } from './features/dashboard/DashboardPage';
import { OrdersPage, PaymentsPage, RefundsPage, WebhookLogsPage } from './features/finance/FinancePages';
import { KioskPage } from './features/kiosk/KioskPage';
import { LandingPage } from './features/landing/LandingPage';
import { AppShell } from './features/layout/AppShell';
import { MachineDetailPage } from './features/machines/MachineDetailPage';
import { MachinesPage } from './features/machines/MachinesPage';
import { MaintenancePlansPage } from './features/maintenance/MaintenancePlansPage';
import { NotificationsPage } from './features/notifications/NotificationsPage';
import { PublicReportPage } from './features/public-report/PublicReportPage';
import { SalesReportsPage } from './features/reports/SalesReportsPage';
import { AuditLogsPage, RolesPage, UsersPage } from './features/system/SystemPages';
import { WorkOrderDetailPage } from './features/work-orders/WorkOrderDetailPage';
import { WorkOrderReviewPage } from './features/work-orders/WorkOrderReviewPage';
import { WorkOrdersPage } from './features/work-orders/WorkOrdersPage';

export function App() {
  return (
    <Routes>
      <Route path="/" element={<LandingPage />} />
      <Route path="/buy" element={<KioskPage />} />
      <Route path="/report/:reportToken" element={<PublicReportPage />} />
      <Route path="/login" element={<LoginPage />} />

      <Route
        path="/admin"
        element={
          <RequireAuth>
            <AppShell />
          </RequireAuth>
        }
      >
        <Route index element={<DashboardPage />} />
        <Route path="notifications" element={<NotificationsPage />} />
        <Route path="account" element={<AccountPage />} />

        <Route path="alerts" element={<AlertsPage />} />
        <Route path="alerts/:id" element={<AlertsPage />} />

        <Route path="work-orders" element={<WorkOrdersPage />} />
        <Route path="work-orders/:id" element={<WorkOrderDetailPage />} />
        <Route
          path="work-orders/:id/review"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <WorkOrderReviewPage />
            </RequireRole>
          }
        />

        <Route path="machines" element={<MachinesPage />} />
        <Route path="machines/:id" element={<MachineDetailPage />} />

        <Route path="products" element={<ProductsPage />} />
        <Route path="batches" element={<BatchesPage />} />
        <Route path="inventory" element={<InventoryPage />} />
        <Route path="pricing" element={<PricingPage />} />
        <Route path="maintenance-plans" element={<MaintenancePlansPage />} />

        <Route path="orders" element={<OrdersPage />} />
        <Route
          path="payments"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <PaymentsPage />
            </RequireRole>
          }
        />
        <Route
          path="webhook-logs"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <WebhookLogsPage />
            </RequireRole>
          }
        />
        <Route
          path="refunds"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <RefundsPage />
            </RequireRole>
          }
        />

        <Route path="customer-reports" element={<CustomerReportsPage />} />
        <Route
          path="reports"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <SalesReportsPage />
            </RequireRole>
          }
        />

        <Route
          path="users"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <UsersPage />
            </RequireRole>
          }
        />
        <Route
          path="roles"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <RolesPage />
            </RequireRole>
          }
        />
        <Route
          path="audit-logs"
          element={
            <RequireRole roles={['ROLE_ADMIN']}>
              <AuditLogsPage />
            </RequireRole>
          }
        />
      </Route>

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}
export default App;
