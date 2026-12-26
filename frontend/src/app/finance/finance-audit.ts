import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { messageFor, Page } from '../shared/api';
import { LabelPipe, Pagination } from '../shared/presentation';
import { Decision, FinanceApi, RequestKey, Settlement, workspaceId } from './finance-api';
import { FinanceLines } from './finance-tables';

@Component({
  imports: [DatePipe, FormsModule, LabelPipe, Pagination, FinanceLines],
  template: `
    <section class="panel" aria-labelledby="allocation-audit">
      <div class="panel-header"><h2 id="allocation-audit">Allocation and reversal history</h2></div>
      @if (allocations(); as data) {
        @if (data.items.length) {
          <div class="inset form-stack">
            @for (item of data.items; track item.id) {
              <details class="finance-candidate">
                <summary>
                  {{ item.type | label }} · {{ item.createdAt | date: 'medium' }} · {{ item.actor }} ·
                  {{ item.lines.length }} {{ item.lines.length === 1 ? 'line' : 'lines' }}
                </summary>
                <p>{{ item.reason }}</p>
                <p class="hint mono wrap">{{ item.id }}</p>
                @if (item.reversesId) {
                  <p>Reverses {{ item.reversesId }}</p>
                }
                @if (item.reversedBy) {
                  <p>Reversed by {{ item.reversedBy }}</p>
                }
                <app-finance-lines [workspace]="id" [lines]="item.lines" />
                @if (!item.reversesId && !item.reversedBy) {
                  <button
                    type="button"
                    class="button compact"
                    [disabled]="busy()"
                    (click)="select(item)"
                  >
                    Reverse allocation
                  </button>
                }
                @if (selected()?.id === item.id) {
                  <form class="form-stack" (ngSubmit)="reverse(item)">
                    <p>This action restores the balances for every line in this group.</p>
                    <label class="field"
                      >Operator ID<input name="actor" maxlength="120" [(ngModel)]="actor" required
                    /></label>
                    <label class="field"
                      >Reversal reason<textarea
                        name="reason"
                        rows="2"
                        maxlength="2000"
                        [(ngModel)]="reason"
                        required
                      ></textarea>
                    </label>
                    <div class="finance-actions">
                      <button
                        type="submit"
                        class="button primary"
                        [disabled]="busy() || !actor.trim() || !reason.trim()"
                      >
                        Confirm reversal
                      </button>
                      <button
                        type="button"
                        class="button"
                        [disabled]="busy()"
                        (click)="selected.set(null)"
                      >
                        Cancel
                      </button>
                    </div>
                  </form>
                }
              </details>
            }
          </div>
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="loadAllocations($event)"
          />
        } @else {
          <p class="inset hint">No allocations have been committed.</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading allocations…</p>
      }
    </section>
    @if (saved()) {
      <p class="notice success" role="status">
        Reversal committed. The original allocation remains in history.
      </p>
    }
    @if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    }
    <section class="panel" aria-labelledby="review-audit">
      <div class="panel-header"><h2 id="review-audit">Exception review history</h2></div>
      @if (decisions(); as data) {
        @if (data.items.length) {
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">Decision</th>
                  <th scope="col">Operator</th>
                  <th scope="col">Reason</th>
                  <th scope="col">Resulting state</th>
                  <th scope="col">Recorded</th>
                </tr>
              </thead>
              <tbody>
                @for (item of data.items; track item.id) {
                  <tr>
                    <th scope="row">{{ item.action | label }}</th>
                    <td>{{ item.actor }}</td>
                    <td class="wrap">{{ item.reason }}</td>
                    <td>{{ item.resultingState | label }}</td>
                    <td>{{ item.createdAt | date: 'medium' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="loadDecisions($event)"
          />
        } @else {
          <p class="inset hint">No review decisions have been recorded.</p>
        }
      } @else if (!error()) {
        <p class="inset hint" role="status">Loading decisions…</p>
      }
    </section>
  `,
})
export class FinanceAudit {
  private readonly api = inject(FinanceApi);
  private readonly key = new RequestKey();
  readonly id = workspaceId();
  readonly allocations = signal<Page<Settlement> | null>(null);
  readonly decisions = signal<Page<Decision> | null>(null);
  readonly selected = signal<Settlement | null>(null);
  readonly busy = signal(false);
  readonly saved = signal(false);
  readonly error = signal('');
  actor = '';
  reason = '';

  constructor() {
    void this.loadAllocations(0);
    void this.loadDecisions(0);
  }

  async loadAllocations(page: number) {
    try {
      this.allocations.set(await this.api.allocations(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  async loadDecisions(page: number) {
    try {
      this.decisions.set(await this.api.decisions(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  select(item: Settlement) {
    this.selected.set(item);
    this.reason = '';
    this.saved.set(false);
    this.error.set('');
  }

  async reverse(item: Settlement) {
    const actor = this.actor.trim();
    const reason = this.reason.trim();
    if (!actor || !reason || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await this.api.reverse(this.id, item.id, this.key.for([item.id, actor, reason]), actor, reason);
      this.key.clear();
      this.selected.set(null);
      this.saved.set(true);
      await this.loadAllocations(0);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }
}
