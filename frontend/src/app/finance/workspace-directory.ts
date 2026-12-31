import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { Pagination } from '../shared/presentation';
import { FinanceApi, RequestKey, RecentWorkspace, Workspace } from './finance-api';

@Component({
  imports: [DatePipe, FormsModule, RouterLink, Pagination],
  template: `
    @if (workspaces(); as data) {
      <div class="welcome" [class.returning]="data.total">
        <section class="intro">
          <img src="clerklet.svg" width="58" height="58" alt="" />
          <h1>Reconciliation made simple.</h1>
          <p>Free, private invoice and payment reconciliation.</p>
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
            <button type="button" class="button quiet" [disabled]="working()" (click)="demo()">
              Open sample workspace
            </button>
          </form>
          <p class="hint">
            Your books stay on this computer during ordinary local use. The sample has its own separate
            records.
          </p>
        </section>
        @if (data.total) {
          <section class="panel recent">
            <div class="panel-header"><h2>Pick up where you left off</h2></div>
            @for (item of data.items; track item.id) {
              <a [routerLink]="['/workspaces', item.id]"
                ><strong>{{ item.name }}</strong
                ><small
                  >{{ item.sample ? 'Sample' : item.revision ? 'Records saved' : 'Ready for import' }} ·
                  Updated {{ item.lastActivity | date: 'short' }}</small
                ></a
              >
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
  name = '';

  constructor() {
    void this.reload(0);
  }

  async reload(page: number) {
    try {
      this.workspaces.set(await this.api.workspaces(page));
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
