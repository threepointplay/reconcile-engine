import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { MinorPipe, Pagination } from '../shared/presentation';
import { Control, FinanceApi, MatchRun, RequestKey, Workspace, workspaceId } from './finance-api';

@Component({
  imports: [RouterLink, RouterLinkActive, RouterOutlet],
  template: `
    <a class="back-link" routerLink="/">All workspaces</a>
    @if (workspace(); as item) {
      <header class="page-header run-header">
        <h1>{{ item.name }}</h1>
        <a class="button" [href]="api.url(item.id) + '/export'" download>Export workspace</a>
      </header>
      <nav class="tabs finance-tabs" aria-label="Workspace sections">
        @for (tab of tabs; track tab.path) {
          <a
            [routerLink]="tab.path"
            routerLinkActive="active"
            [routerLinkActiveOptions]="{ exact: tab.path === './' }"
            ariaCurrentWhenActive="page"
            >{{ tab.label }}</a
          >
        }
      </nav>
      <router-outlet />
    } @else if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    } @else {
      <p class="notice" role="status">Loading workspace…</p>
    }
  `,
})
export class PersistentWorkspace {
  protected readonly api = inject(FinanceApi);
  readonly workspace = signal<Workspace | null>(null);
  readonly error = signal('');
  readonly tabs = [
    { path: './', label: 'Overview' },
    { path: 'imports', label: 'Imports' },
    { path: 'invoices', label: 'Invoices' },
    { path: 'payments', label: 'Payments' },
    { path: 'exceptions', label: 'Exceptions' },
    { path: 'allocate', label: 'Allocate' },
    { path: 'audit', label: 'Audit' },
  ];

  constructor() {
    const id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
    void this.api
      .workspace(id)
      .then((workspace) => this.workspace.set(workspace))
      .catch((error: unknown) => this.error.set(messageFor(error)));
  }
}

@Component({
  imports: [DatePipe, FormsModule, RouterLink, MinorPipe, Pagination],
  template: `
    <section class="panel" aria-labelledby="finance-controls">
      <div class="panel-header"><h2 id="finance-controls">Financial controls</h2></div>
      @if (controls(); as balances) {
        @if (balances.length) {
          <div class="table-scroll">
            <table class="numeric">
              <thead>
                <tr>
                  <th scope="col">Currency</th>
                  <th scope="col">Invoiced</th>
                  <th scope="col">Paid in</th>
                  <th scope="col">Allocated</th>
                  <th scope="col">Outstanding</th>
                  <th scope="col">Unapplied</th>
                  <th scope="col">Conservation</th>
                </tr>
              </thead>
              <tbody>
                @for (item of balances; track item.currency) {
                  <tr>
                    <th scope="row">{{ item.currency }}</th>
                    <td>{{ item.invoiceTotal | minor }}</td>
                    <td>{{ item.paymentTotal | minor }}</td>
                    <td class="confirmed">{{ item.allocated | minor }}</td>
                    <td>{{ item.outstanding | minor }}</td>
                    <td>{{ item.unapplied | minor }}</td>
                    <td>{{ item.valid ? 'Balanced' : 'Check failed' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        } @else {
          <p class="inset hint">
            <a routerLink="imports">Import invoices or payments</a> to get started.
          </p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading controls…</p>
      }
    </section>

    @if (controls()?.length) {
      <section class="panel" aria-labelledby="run-reconciliation">
        <div class="panel-header"><h2 id="run-reconciliation">Run reconciliation</h2></div>
        <form class="inset form-stack" (ngSubmit)="reconcile()">
          <label class="field"
            >Date window in days
            <input
              type="number"
              name="window"
              min="0"
              max="365"
              step="1"
              required
              [(ngModel)]="window"
            />
          </label>
          <label class="checkbox"
            ><input type="checkbox" name="autoReferences" [(ngModel)]="autoReferences" /> Apply eligible
            explicit invoice references automatically</label
          >
          <button
            type="submit"
            class="button primary"
            [disabled]="working() || window === null || window < 0 || window > 365"
          >
            {{ working() ? 'Reconciling…' : 'Run reconciliation' }}
          </button>
        </form>
      </section>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }

    <section class="panel" aria-labelledby="finance-history">
      <div class="panel-header"><h2 id="finance-history">Reconciliation history</h2></div>
      @if (runs(); as history) {
        @if (history.items.length) {
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">Run</th>
                  <th scope="col">Applied groups</th>
                  <th scope="col">Exceptions</th>
                  <th scope="col">Report</th>
                </tr>
              </thead>
              <tbody>
                @for (run of history.items; track run.id) {
                  <tr>
                    <td>{{ run.createdAt | date: 'medium' }}</td>
                    <td>{{ run.snapshot.automaticGroups }}</td>
                    <td>
                      <a [routerLink]="'exceptions'" [queryParams]="{ run: run.id }"
                        >{{ run.snapshot.exceptions }} cases</a
                      >
                    </td>
                    <td>
                      <a [href]="api.url(id) + '/runs/' + run.id + '/report'" download
                        >Download report</a
                      >
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <app-pagination
            [page]="history.page"
            [size]="history.size"
            [total]="history.total"
            (pageChange)="loadRuns($event)"
          />
        } @else {
          <p class="inset hint">No reconciliation runs yet.</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading history…</p>
      }
    </section>
  `,
})
export class FinanceOverview {
  protected readonly api = inject(FinanceApi);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly request = new RequestKey();
  readonly id = workspaceId();
  readonly controls = signal<Control[] | null>(null);
  readonly runs = signal<Page<MatchRun> | null>(null);
  readonly error = signal('');
  readonly working = signal(false);
  window: number | null = 30;
  autoReferences = true;

  constructor() {
    void this.refresh();
  }

  private async refresh() {
    try {
      this.controls.set(await this.api.controls(this.id));
    } catch (error) {
      this.error.set(messageFor(error));
    }
    await this.loadRuns(0);
  }

  async loadRuns(page: number) {
    try {
      this.runs.set(await this.api.runs(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  async reconcile() {
    if (!this.controls()?.length || this.working()) return;
    if (this.window == null || !Number.isInteger(this.window)) {
      this.error.set('Enter a whole number of days.');
      return;
    }
    this.error.set('');
    this.working.set(true);
    try {
      const run = await this.api.run(
        this.id,
        this.request.for([this.window, this.autoReferences]),
        this.window,
        this.autoReferences,
      );
      this.request.clear();
      await this.router.navigate(['exceptions'], {
        relativeTo: this.route,
        queryParams: { run: run.id, view: 'current' },
      });
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.working.set(false);
    }
  }
}
