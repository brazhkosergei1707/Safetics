import { RolesPage } from './pages/users/RolesPage'
import { App as AntApp, ConfigProvider } from 'antd'
import enUS from 'antd/locale/en_US'
import ukUA from 'antd/locale/uk_UA'
import { useTranslation } from 'react-i18next'
import { createBrowserRouter, RouterProvider } from 'react-router'
import { AppLayout } from './layout/AppLayout'
import { RequireAuth } from './layout/RequireAuth'
import { AssetsPage } from './pages/assets/AssetsPage'
import { AuditLogPage } from './pages/AuditLogPage'
import { CustomersPage } from './pages/customers/CustomersPage'
import { DashboardPage } from './pages/DashboardPage'
import { LoginPage } from './pages/LoginPage'
import { PersonnelPage } from './pages/personnel/PersonnelPage'
import { PlatformCompaniesPage } from './pages/platform/PlatformCompaniesPage'
import { PlaceholderPage } from './pages/PlaceholderPage'
import { SummaryReportPage } from './pages/reports/SummaryReportPage'
import { ItemsPage } from './pages/items/ItemsPage'
import { WarehousePage } from './pages/warehouse/WarehousePage'
import { PortalStockPage } from './pages/warehouse/PortalStockPage'
import { ProjectDetailPage } from './pages/projects/ProjectDetailPage'
import { ProjectsPage } from './pages/projects/ProjectsPage'
import { MyTasksPage } from './pages/tasks/MyTasksPage'
import { PortalMonthlyPage } from './pages/monthly/PortalMonthlyPage'
import { ReviewPage } from './pages/review/ReviewPage'
import { UsersPage } from './pages/users/UsersPage'

const router = createBrowserRouter([
  { path: '/login', element: <LoginPage /> },
  {
    path: '/',
    element: (
      <RequireAuth>
        <AppLayout />
      </RequireAuth>
    ),
    children: [
      { index: true, element: <DashboardPage /> },
      { path: 'my-tasks', element: <MyTasksPage /> },
      { path: 'projects', element: <ProjectsPage /> },
      { path: 'projects/:id', element: <ProjectDetailPage /> },
      { path: 'customers', element: <CustomersPage /> },
      { path: 'personnel', element: <PersonnelPage /> },
      { path: 'users', element: <UsersPage /> },
      { path: 'roles', element: <RolesPage /> },
      { path: 'platform', element: <PlatformCompaniesPage /> },
      { path: 'assets', element: <AssetsPage /> },
      { path: 'reports', element: <SummaryReportPage /> },
      { path: 'items', element: <ItemsPage /> },
      { path: 'review', element: <ReviewPage /> },
      { path: 'monthly', element: <PortalMonthlyPage /> },
      { path: 'stock', element: <WarehousePage /> },
      { path: 'materials', element: <PortalStockPage /> },
      { path: 'hse', element: <PlaceholderPage titleKey="nav.hse" /> },
      { path: 'audit-log', element: <AuditLogPage /> },
    ],
  },
])

export function App() {
  const { i18n } = useTranslation()

  return (
    <ConfigProvider
      locale={i18n.language === 'uk' ? ukUA : enUS}
      theme={{ token: { colorPrimary: '#c2410c', borderRadius: 6 } }}
    >
      {/* AntApp дає message/modal з поточною темою через App.useApp() */}
      <AntApp>
        <RouterProvider router={router} />
      </AntApp>
    </ConfigProvider>
  )
}
