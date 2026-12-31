import { Routes } from '@angular/router';

export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    title: 'Workspaces | Clerklet',
    loadComponent: () =>
      import('./finance/workspace-directory').then((module) => module.WorkspaceDirectory),
  },
  {
    path: 'workspaces/:workspaceId',
    title: 'Reconciliation workspace | Clerklet',
    loadComponent: () =>
      import('./finance/persistent-workspace').then((module) => module.PersistentWorkspace),
    children: [
      {
        path: '',
        pathMatch: 'full',
        loadComponent: () =>
          import('./finance/persistent-workspace').then((module) => module.FinanceOverview),
      },
      {
        path: 'export',
        loadComponent: () => import('./finance/persistent-workspace').then((m) => m.Reports),
      },
      {
        path: 'imports',
        loadComponent: () => import('./finance/finance-import').then((module) => module.FinanceImport),
      },
      {
        path: 'invoices',
        data: { kind: 'invoice' },
        loadComponent: () =>
          import('./finance/finance-balances').then((module) => module.FinanceBalances),
      },
      {
        path: 'payments',
        data: { kind: 'payment' },
        loadComponent: () =>
          import('./finance/finance-balances').then((module) => module.FinanceBalances),
      },
      {
        path: 'allocate',
        loadComponent: () =>
          import('./finance/finance-allocate').then((module) => module.FinanceAllocate),
      },
      {
        path: 'exceptions',
        loadComponent: () =>
          import('./finance/finance-exceptions').then((module) => module.FinanceExceptions),
      },
      {
        path: 'audit',
        loadComponent: () => import('./finance/finance-audit').then((module) => module.FinanceAudit),
      },
    ],
  },
  {
    path: 'legacy',
    title: 'V3 overview | Clerklet',
    loadComponent: () => import('./runs/overview').then((module) => module.Overview),
  },
  {
    path: 'import',
    title: 'Import files | Clerklet',
    loadComponent: () => import('./runs/import-run').then((module) => module.ImportRun),
  },
  {
    path: 'runs',
    pathMatch: 'full',
    title: 'Run history | Clerklet',
    loadComponent: () => import('./runs/history').then((module) => module.History),
  },
  {
    path: 'runs/:runId',
    title: 'Run workspace | Clerklet',
    loadComponent: () => import('./runs/run-workspace').then((module) => module.RunWorkspace),
    children: [
      {
        path: '',
        pathMatch: 'full',
        loadComponent: () => import('./runs/run-summary').then((module) => module.RunSummary),
      },
      {
        path: 'exceptions',
        loadComponent: () => import('./review/investigation').then((module) => module.Investigation),
      },
      {
        path: 'audit',
        loadComponent: () => import('./runs/audit').then((module) => module.Audit),
      },
    ],
  },
  { path: '**', redirectTo: '' },
];
