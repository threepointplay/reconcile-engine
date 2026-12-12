import { Routes } from '@angular/router';

export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    title: 'Overview | Reconcile Engine',
    loadComponent: () => import('./runs/overview').then((module) => module.Overview),
  },
  {
    path: 'import',
    title: 'Import files | Reconcile Engine',
    loadComponent: () => import('./runs/import-run').then((module) => module.ImportRun),
  },
  {
    path: 'runs',
    pathMatch: 'full',
    title: 'Run history | Reconcile Engine',
    loadComponent: () => import('./runs/history').then((module) => module.History),
  },
  {
    path: 'runs/:runId',
    title: 'Run workspace | Reconcile Engine',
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
