import { ActionList } from '../action-list';
import { DatePipe, NgTemplateOutlet } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { firstValueFrom, retry, timeout, timer } from 'rxjs';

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
  imports: [ActionList, NgTemplateOutlet, DatePipe, FormsModule, RouterLink, Pagination],
  template: `
    <ng-template #manage let-item>
      <app-action-list [label]="'Manage ' + item.name">
        <span trigger aria-hidden="true">•••</span>
        <button (click)="edit(item, true, changes)">Rename</button>
        <button (click)="edit(item, false, changes)">Archive workspace</button>
      </app-action-list>
    </ng-template>
    <dialog
      #changes
      class="panel directory-dialog"
      aria-labelledby="change-title"
      (cancel)="working() && $event.preventDefault()"
    >
      @if (editing(); as item) {
        <form (ngSubmit)="save(item, changes)">
          <h2 id="change-title">{{ renaming ? 'Rename workspace' : 'Archive this workspace?' }}</h2>
          @if (renaming) {
            <label class="field"
              >Workspace name<input name="newName" [(ngModel)]="newName" maxlength="120" required
            /></label>
          } @else {
            <p>
              <strong>{{ item.name }}</strong>
            </p>
            <p>
              Hide this workspace and pause changes. All records and reconciliation history stay on this
              computer and in future backups.
            </p>
            <p>Reopen it anytime from Archived workspaces. Your other workspaces won’t change.</p>
          }
          @if (editError()) {
            <p role="alert" class="notice danger">{{ editError() }}</p>
          }
          <div class="dialog-actions">
            <button type="button" class="button" [disabled]="working()" (click)="changes.close()">
              Cancel
            </button>
            <button class="button primary" [disabled]="working() || (renaming && !newName.trim())">
              {{ renaming ? 'Save' : 'Archive workspace' }}
            </button>
          </div>
        </form>
      }
    </dialog>
    @if (workspaces(); as data) {
      <div class="welcome" [class.returning]="data.total">
        @if (archived()) {
          <h1 class="archive-title">Archived workspaces</h1>
          @if (!data.total) {
            <p>No archived workspaces.</p>
          }
        } @else if (data.total) {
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
              <div class="workspace-row">
                <a class="button primary" [routerLink]="['/workspaces', item.id]">Continue</a
                ><ng-container
                  [ngTemplateOutlet]="manage"
                  [ngTemplateOutletContext]="{ $implicit: item }"
                />
              </div>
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
        @if (!archived() && (!data.total || creating())) {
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
            @if (!archived()) {
              <div class="panel-header"><h2>Recent workspaces</h2></div>
            }
            @for (item of data.items; track item.id) {
              @if (item.id !== last()?.id) {
                <div class="workspace-row">
                  @if (archived()) {
                    <strong style="flex:1">{{ item.name }}</strong>
                    <button class="button compact" [disabled]="working()" (click)="save(item)">
                      Unarchive
                    </button>
                  } @else {
                    <a [routerLink]="['/workspaces', item.id]"
                      ><strong>{{ item.name }}</strong
                      ><small
                        >{{
                          item.sample ? 'Sample' : item.revision ? 'Records saved' : 'Ready for import'
                        }}
                        · Updated {{ item.lastActivity | date: 'short' }}</small
                      ></a
                    >
                    @if (!item.sample) {
                      <ng-container
                        [ngTemplateOutlet]="manage"
                        [ngTemplateOutletContext]="{ $implicit: item }"
                      />
                    }
                  }
                </div>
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
        <button class="link archive-link" [disabled]="working()" (click)="reload(0, !archived())">
          {{ archived() ? 'Back to workspaces' : 'Archived workspaces' }}
        </button>
      </div>
    } @else if (!error()) {
      <section class="intro" role="status">
        <img src="clerklet.svg" width="58" height="58" alt="" />
        <p>Getting Clerklet ready…</p>
      </section>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
      @if (!workspaces()) {
        <button type="button" class="button primary" (click)="reload(0)">Try again</button>
      }
    }
  `,
})
export class WorkspaceDirectory {
  private readonly destroyRef = inject(DestroyRef);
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

  readonly archived = signal(false);
  readonly editing = signal<Workspace | null>(null);
  readonly editError = signal('');
  renaming = false;
  newName = '';
  edit(item: Workspace, rename: boolean, dialog: HTMLDialogElement) {
    this.editing.set(item);
    this.renaming = rename;
    this.newName = item.name;
    this.editError.set('');
    setTimeout(() => {
      dialog.showModal();
      if (rename) dialog.querySelector('input')?.select();
    });
  }

  async save(item: Workspace, dialog?: HTMLDialogElement) {
    if (this.working()) return;
    this.working.set(true);
    try {
      await this.api.manage(
        item,
        !dialog ? 'UNARCHIVE' : this.renaming ? 'RENAME' : 'ARCHIVE',
        this.newName.trim(),
      );
      dialog?.close();
      await this.reload(0, false);
    } catch (error) {
      (dialog ? this.editError : this.error).set(messageFor(error));
    } finally {
      this.working.set(false);
    }
  }

  private generation = 0;
  async reload(page: number, archived = this.archived()) {
    const generation = ++this.generation;
    this.error.set('');
    const opening = !this.workspaces();
    try {
      const request = this.api.workspaces(page, archived);
      // The static page can load before Spring accepts database-backed requests.
      const ready = opening
        ? request.pipe(
            retry({
              delay: (error, attempt) => {
                if (
                  !(error instanceof HttpErrorResponse) ||
                  ![0, 502, 503, 504].includes(error.status)
                ) {
                  throw error;
                }
                return timer(Math.min(500 * 2 ** (attempt - 1), 3000));
              },
            }),
            timeout(90_000),
          )
        : request;
      const data = await firstValueFrom(ready.pipe(takeUntilDestroyed(this.destroyRef)));
      if (generation !== this.generation) return;
      if (page === 0 && data.total && !archived) {
        const id = preference('last');
        let last: Workspace | undefined = data.items.find((i) => !i.sample && i.id === id);
        if (!last && /^[a-f0-9-]{36}$/.test(id) && data.total > data.size) {
          last = await this.api.workspace(id).catch(() => undefined);
        }
        last ??= data.items.find((i) => !i.sample);
        if (generation !== this.generation) return;
        this.current.set(null);
        this.last.set(last ?? null);
        if (last)
          void this.api
            .current(last.id)
            .then((s) => {
              if (this.last()?.id === last?.id) this.current.set(s);
            })
            .catch(() => {
              if (this.last()?.id === last?.id) this.current.set(null);
            });
      } else if (archived || !data.total) {
        this.last.set(null);
        this.current.set(null);
      }
      this.archived.set(archived);
      this.workspaces.set(data);
    } catch (error) {
      if (this.destroyRef.destroyed) return;
      this.error.set(
        opening && !(error instanceof HttpErrorResponse && error.error?.detail)
          ? 'Clerklet couldn’t load your workspaces. Check that the local application is running. If this continues, check the startup logs before restarting.'
          : messageFor(error),
      );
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
