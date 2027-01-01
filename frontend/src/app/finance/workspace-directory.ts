import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { Pagination } from '../shared/presentation';
import {
  FinanceApi,
  preference,
  CurrentWork,
  RequestKey,
  RecentWorkspace,
  Workspace,
} from './finance-api';

@Component({
  imports: [DatePipe, FormsModule, RouterLink, Pagination],
  template: `
    @if (workspaces(); as data) {
      <div class="welcome" [class.returning]="data.total">
        @if (data.total) {
          <h1>Pick up where you left off</h1>
          @if (last(); as item) {
            <section class="prompt">
              <div>
                <h2>{{ item.name }}</h2>
                @if (current(); as state) {
                  <p>{{ status(state) }}</p>
                } @else {
                  <p>Saved workspace</p>
                }
              </div>
              <a class="button primary" [routerLink]="['/workspaces', item.id]">Continue</a>
            </section>
          }
          <div class="finance-actions">
            <button
              class="button"
              type="button"
              [attr.aria-expanded]="creating()"
              (click)="creating.set(!creating())"
            >
              {{ creating() ? 'Cancel' : 'New workspace' }}
            </button>
            <button class="button quiet" type="button" [disabled]="working()" (click)="demo()">
              Open sample workspace
            </button>
          </div>
        }
        @if (!data.total || creating()) {
          <section class="intro">
            @if (!data.total) {
              <img src="clerklet.svg" width="58" height="58" alt="" />
              <h1>Reconciliation made simple.</h1>
              <p>Free, private invoice and payment reconciliation.</p>
            }
            <form class="form-stack" (ngSubmit)="create()">
              <label class="field"
                >Workspace name<input
                  placeholder="Your business or project"
                  name="workspaceName"
                  [(ngModel)]="name"
                  maxlength="120"
                  required
              /></label>
              <button class="button primary" [disabled]="working() || !name.trim()">
                {{ working() ? 'Opening…' : data.total ? 'Create workspace' : 'Start reconciliation' }}
              </button>
              @if (!data.total) {
                <button type="button" class="button quiet" [disabled]="working()" (click)="demo()">
                  Open sample workspace
                </button>
              }
            </form>
            <p class="hint">
              Your books stay on this computer during ordinary local use. The sample has its own separate
              records.
            </p>
          </section>
        }
        @if (data.total > (last() ? 1 : 0)) {
          <section class="panel recent">
            <div class="panel-header"><h2>Recent workspaces</h2></div>
            @for (item of data.items; track item.id) {
              @if (item.id !== last()?.id) {
                <a [routerLink]="['/workspaces', item.id]"
                  ><strong>{{ item.name }}</strong
                  ><small
                    >{{
                      item.sample ? 'Sample' : item.revision ? 'Records saved' : 'Ready for import'
                    }}
                    · Updated {{ item.lastActivity | date: 'short' }}</small
                  ></a
                >
              }
            }
            <app-pagination
              [page]="data.page"
              [size]="data.size"
              [total]="data.total"
              (pageChange)="reload($event)"
            />
          </section>
        }
      </div>
    } @else if (!error()) {
      <p role="status">Opening your workspaces…</p>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
  `,
})
export class WorkspaceDirectory {
  private readonly api = inject(FinanceApi);
  private readonly router = inject(Router);
  private readonly key = new RequestKey();
  readonly workspaces = signal<Page<RecentWorkspace> | null>(null);
  readonly error = signal('');
  readonly working = signal(false);
  readonly creating = signal(false);
  readonly last = signal<Workspace | null>(null);
  readonly current = signal<CurrentWork | null>(null);
  status(s: CurrentWork) {
    if (s.progress.some((p) => !p.control.valid)) return 'Check balances';
    if (s.reviewComplete) return 'Review complete · Reports available';
    if (s.counts.total)
      return s.counts.total + (s.counts.total === 1 ? ' item' : ' items') + ' to review';
    return s.assessment === 'EMPTY' ? 'Ready for import' : 'Check balances';
  }
  name = '';

  constructor() {
    void this.reload(0);
  }

  async reload(page: number) {
    try {
      const data = await this.api.workspaces(page);
      if (page === 0 && data.total) {
        const id = preference('last');
        let last: Workspace | undefined = data.items.find((i) => !i.sample && i.id === id);
        if (!last && /^[a-f0-9-]{36}$/.test(id) && data.total > data.size) {
          last = await this.api.workspace(id).catch(() => undefined);
        }
        last ??= data.items.find((i) => !i.sample);
        this.last.set(last ?? null);
        if (last)
          void this.api
            .current(last.id)
            .then((s) => this.current.set(s))
            .catch(() => this.current.set(null));
      }
      this.workspaces.set(data);
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  create() {
    if (!this.name.trim()) {
      this.error.set('Give your workspace a name to get started.');
      return;
    }
    return this.open(() => this.api.create(this.key.for(this.name.trim()), this.name.trim()));
  }
  demo() {
    return this.open(() => this.api.demo());
  }

  private async open(load: () => Promise<Workspace>) {
    this.working.set(true);
    this.error.set('');
    try {
      const workspace = await load();
      await this.router.navigate(
        workspace.revision ? ['/workspaces', workspace.id] : ['/workspaces', workspace.id, 'imports'],
      );
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.working.set(false);
    }
  }
}
