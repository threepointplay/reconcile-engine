import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';

import { messageFor, Page } from '../shared/api';
import { Pagination } from '../shared/presentation';
import { FinanceApi, RequestKey, Workspace } from './finance-api';

@Component({
  imports: [DatePipe, FormsModule, RouterLink, Pagination],
  template: `
    <header class="page-header">
      <div>
        <h1>Reconciliation workspaces</h1>
        <p>Track invoice and payment balances across imports.</p>
      </div>
    </header>
    <div class="import-grid">
      <section class="panel" aria-labelledby="workspace-list">
        <div class="panel-header"><h2 id="workspace-list">Open a workspace</h2></div>
        @if (workspaces(); as data) {
          @if (data.items.length) {
            <div class="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th scope="col">Workspace</th>
                    <th scope="col">Created</th>
                  </tr>
                </thead>
                <tbody>
                  @for (item of data.items; track item.id) {
                    <tr>
                      <th scope="row">
                        <a [routerLink]="['/workspaces', item.id]">{{ item.name }}</a>
                      </th>
                      <td>{{ item.createdAt | date: 'mediumDate' }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            <app-pagination
              [page]="data.page"
              [size]="data.size"
              [total]="data.total"
              (pageChange)="reload($event)"
            />
          } @else {
            <p class="inset hint">Create a workspace to start importing files.</p>
          }
        } @else if (!error()) {
          <p class="inset hint" role="status">Loading workspaces…</p>
        }
      </section>
      <section class="panel" aria-labelledby="new-workspace">
        <div class="panel-header"><h2 id="new-workspace">Create a workspace</h2></div>
        <form class="inset form-stack" (ngSubmit)="create()">
          <label class="field"
            >Workspace name
            <input name="workspaceName" [(ngModel)]="name" maxlength="120" required />
          </label>
          <button type="submit" class="button primary" [disabled]="working() || !name.trim()">
            Create workspace
          </button>
          <button type="button" class="button" [disabled]="working()" (click)="demo()">
            Open sample workspace
          </button>
        </form>
      </section>
    </div>
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
  `,
})
export class WorkspaceDirectory {
  private readonly api = inject(FinanceApi);
  private readonly router = inject(Router);
  private readonly key = new RequestKey();
  readonly workspaces = signal<Page<Workspace> | null>(null);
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
      await this.router.navigate(['/workspaces', workspace.id]);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.working.set(false);
    }
  }
}
