import { DatePipe } from '@angular/common';
import { Component, inject, signal, input, computed } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { messageFor } from '../shared/api';
import { MinorPipe } from '../shared/presentation';
import { Desktop } from '../desktop';
import {
  AllocationContext,
  Control,
  CurrentWork,
  FinanceApi,
  RequestKey,
  preference,
  Workspace,
  workspaceId,
} from './finance-api';

@Component({
  providers: [AllocationContext],
  imports: [RouterLink, RouterLinkActive, RouterOutlet],
  template: `
    @if (workspace(); as item) {
      <header class="page-header">
        <h1>{{ item.name }}</h1>
        <a class="button" routerLink="export" (click)="desktop.activity($event, item.id, item.revision)"
          >Export ↓</a
        >
      </header>
      @if (item.id === '1683c444-f29a-4610-9387-f245b82fee04') {
        <p class="sample">
          Sample data · Try things here. Keep your own records in
          <a routerLink="/">a separate workspace</a>.
        </p>
      }
      <nav class="sections" aria-label="Workspace sections">
        @for (tab of tabs; track tab.path) {
          <a
            [routerLink]="tab.path"
            (click)="desktop.activity($event, item.id, item.revision)"
            routerLinkActive="active"
            [routerLinkActiveOptions]="{ exact: tab.path === './' }"
            ariaCurrentWhenActive="page"
            [class.alternate]="
              (tab.path === 'invoices' && router.url.includes('/payments')) ||
              (tab.path === 'exceptions' && router.url.includes('/allocate'))
            "
            >{{ tab.label }}</a
          >
        }
      </nav>
      <router-outlet />
    } @else if (error()) {
      <p class="notice danger" role="alert">{{ error() }}</p>
    } @else {
      <p role="status">Opening workspace…</p>
    }
  `,
})
export class PersistentWorkspace {
  readonly desktop = inject(Desktop);
  readonly router = inject(Router);
  readonly workspace = signal<Workspace | null>(null);
  readonly error = signal('');
  readonly tabs = [
    { path: './', label: 'Overview' },
    { path: 'imports', label: 'Import' },
    { path: 'exceptions', label: 'Review' },
    { path: 'invoices', label: 'Balances' },
    { path: 'audit', label: 'History' },
  ];
  constructor() {
    const id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
    inject(AllocationContext).begin(id);
    void inject(FinanceApi)
      .workspace(id)
      .then((item) => {
        this.workspace.set(item);
        if (item.id !== '1683c444-f29a-4610-9387-f245b82fee04') preference('last', item.id);
      })
      .catch((e: unknown) => this.error.set(messageFor(e)));
  }
}

// Limit conversion to a bounded display value. Leave every monetary figure in minor units.
export function percent(c: Control) {
  if (!c.valid || c.paymentTotal === '0') return null;
  return Number((BigInt(c.allocated) * 1000n) / BigInt(c.paymentTotal)) / 10;
}
export function nextTask(s: CurrentWork) {
  const rows = s.progress.map((p) => p.control);
  if (rows.some((c) => !c.valid) || (!rows.length && s.assessment !== 'EMPTY')) return 'check';
  if (s.assessment === 'LIMITED' || s.counts.unassessed || s.runCoverage === 'LIMITED') return 'review';
  if (s.counts.blocked && !rows.length) return 'review';
  if (!rows.length) return 'start';
  if (
    s.reviewComplete &&
    !s.counts.total &&
    s.assessment === 'ASSESSED' &&
    rows.some((c) => c.paymentTotal !== '0')
  )
    return rows.some((c) => c.unapplied !== '0')
      ? 'reviewed'
      : rows.some((c) => c.outstanding !== '0')
        ? 'owed'
        : 'clear';
  if (rows.every((c) => c.invoiceTotal === '0')) return 'invoice';
  if (rows.every((c) => c.paymentTotal === '0')) return 'payment';
  if (s.newRecordsSinceRun && rows.some((c) => c.unapplied !== '0' && c.outstanding !== '0'))
    return 'match';
  return 'review';
}

@Component({
  selector: 'app-progress',
  imports: [RouterLink, MinorPipe, DatePipe],
  template: ` @if (state(); as s) {
    @if (task() === 'check') {
      <p role="alert" class="notice danger">
        We couldn’t verify these balances. Check your records before continuing.
      </p>
    } @else {
      @if (compact()) {
        <div class="summary-strip">
          @for (entry of s.progress; track entry.control.currency) {
            @let c = entry.control;
            <div>
              <strong>{{
                percent(c) === null
                  ? 'No ' + c.currency + ' payments'
                  : percent(c) + '% of ' + c.currency + ' payments allocated'
              }}</strong>
              <a
                [routerLink]="[base, 'payments']"
                [queryParams]="{ currency: c.currency, status: 'AVAILABLE' }"
                >{{ c.unapplied | minor: c.currency }} unapplied</a
              >
              <a
                [routerLink]="[base, 'invoices']"
                [queryParams]="{ currency: c.currency, status: 'AVAILABLE' }"
                >{{ c.outstanding | minor: c.currency }} outstanding</a
              >
            </div>
          }
        </div>
      } @else {
        <div [class.currency-pair]="s.progress.length === 2">
          @for (entry of s.progress; track entry.control.currency) {
            @let c = entry.control;
            <section class="panel currency" [attr.aria-label]="c.currency + ' balances'">
              <div class="section-heading">
                <h2>
                  {{ c.currency }} ·
                  {{ percent(c) === null ? 'No payments yet' : percent(c) + '% of payments allocated' }}
                </h2>
                <span class="hint">{{ entry.counts.total }} to review</span>
              </div>
              @if (percent(c) !== null) {
                <div class="meter" aria-hidden="true"><span [style.width.%]="percent(c)"></span></div>
              }
              <div class="amounts">
                <a [routerLink]="[base, 'payments']" [queryParams]="{ currency: c.currency }"
                  >Payments received<strong>{{ c.paymentTotal | minor: c.currency }}</strong></a
                >
                <a
                  [routerLink]="[base, 'payments']"
                  [queryParams]="{ currency: c.currency, status: 'APPLIED' }"
                  >Allocated<strong>{{ c.allocated | minor: c.currency }}</strong></a
                >
                <a
                  [routerLink]="[base, 'payments']"
                  [queryParams]="{ currency: c.currency, status: 'AVAILABLE' }"
                  >Unapplied<strong>{{ c.unapplied | minor: c.currency }}</strong></a
                >
                <a
                  [routerLink]="[base, 'invoices']"
                  [queryParams]="{ currency: c.currency, status: 'AVAILABLE' }"
                  >Outstanding invoices<strong>{{ c.outstanding | minor: c.currency }}</strong
                  ><small>of {{ c.invoiceTotal | minor: c.currency }} invoiced</small></a
                >
              </div>
            </section>
          }
        </div>
      }
      @if (s.counts.total) {
        <p class="counts">
          <a [routerLink]="[base, 'exceptions']"
            >{{ s.counts.total }} {{ s.counts.total === 1 ? 'item' : 'items' }} to review</a
          >
          @if (s.counts.blocked) {
            · {{ s.counts.blocked }} blocked
          }
          @if (s.counts.unassessed) {
            · {{ s.counts.unassessed }} unassessed
          }
        </p>
      }
      @if (s.assessment === 'LIMITED' || s.runCoverage === 'LIMITED') {
        <p class="notice" role="status">
          Matching reached a search limit. Check unassessed records manually.
        </p>
      }
      @if (s.progress.length) {
        <p class="hint freshness">
          Updated {{ s.asOf | date: 'shortTime' }} ·
          @switch (s.runCoverage) {
            @case ('NO_RUN') {
              No saved match yet. Suggestions use current balances.
            }
            @case ('STALE') {
              Balances changed since matching. You’re seeing the latest balances.
            }
            @default {
              Showing current balances.
            }
          }
        </p>
      }
      @if (task() === 'reviewed' || task() === 'owed' || task() === 'clear') {
        <section class="prompt" role="status">
          <div class="step">
            <img width="52" height="52" src="reviewed.svg" alt="" class="little-check" />
            <div>
              <h2>{{ task() === 'clear' ? 'All tidy!' : 'Review complete' }}</h2>
              <p>
                {{
                  task() === 'clear'
                    ? 'No current payment or evidence issues. All invoices are settled.'
                    : 'All payments have been reviewed. Your records are saved.'
                }}
              </p>
              @for (row of s.progress; track row.control.currency) {
                @let c = row.control;
                @if (c.unapplied !== '0') {
                  <p>{{ c.unapplied | minor: c.currency }} remains unapplied.</p>
                }
                @if (c.outstanding !== '0') {
                  <p>{{ c.outstanding | minor: c.currency }} in invoices remains outstanding.</p>
                }
              }
            </div>
          </div>
          <a class="button primary" [routerLink]="[base, 'export']">Export results</a>
        </section>
      }
    }
  }`,
})
export class Progress {
  readonly state = input.required<CurrentWork>();
  readonly compact = input(false);
  readonly task = computed(() => nextTask(this.state()));
  readonly base = '/workspaces/' + workspaceId();
  readonly percent = percent;
}

@Component({
  selector: 'app-guidance',
  imports: [RouterLink, FormsModule, Progress],
  template: `
    @if (state(); as s) {
      @if (task() !== 'check') {
        @if (task() !== 'match' && !s.reviewComplete) {
          <section class="prompt">
            <div class="step">
              <div>
                @switch (task()) {
                  @case ('start') {
                    <h2>Let’s get your books in order.</h2>
                    <p>Start with invoices, payments or both. You can add more at any time.</p>
                  }
                  @case ('invoice') {
                    <h2>Let’s bring in your invoices.</h2>
                    <p>Your payments are here. Add the invoices they belong to.</p>
                  }
                  @case ('payment') {
                    <h2>That’s a good start.</h2>
                    <p>Your invoices are here. Add payments when you have them.</p>
                  }
                  @case ('review') {
                    <h2>Let’s take a closer look.</h2>
                    <p>Check the remaining payments and any issues with your files.</p>
                  }
                }
              </div>
            </div>
            @switch (task()) {
              @case ('review') {
                <a class="button primary" [routerLink]="[base, 'exceptions']"
                  >Review payments and issues</a
                >
              }
              @default {
                @if (!importing()) {
                  <a class="button primary" [routerLink]="[base, 'imports']">{{
                    task() === 'start' ? 'Import invoices or payments' : 'Import ' + task() + 's'
                  }}</a>
                }
              }
            }
          </section>
        }
        @if (s.progress.length && task() !== 'invoice' && task() !== 'payment') {
          <details class="matching" [open]="task() === 'match'">
            <summary>
              {{
                task() === 'match' ? 'Ready to match payments' : 'Match payments again or change options'
              }}
            </summary>
            <form (ngSubmit)="match()" class="match-form">
              <div>
                <label class="checkbox"
                  ><input
                    type="checkbox"
                    name="automatic"
                    [(ngModel)]="automatic"
                    [disabled]="working()"
                  />Apply eligible invoice references automatically</label
                >
                <p class="hint">
                  {{
                    automatic
                      ? 'Matching will apply eligible, noncompeting invoice references immediately. Other suggestions need your approval.'
                      : 'Review only. No money will be applied until you confirm.'
                  }}
                </p>
                <details>
                  <summary>Date window · {{ days }} days</summary>
                  <label class="field"
                    >Days between invoice and payment<input
                      type="number"
                      min="0"
                      max="365"
                      step="1"
                      name="days"
                      [(ngModel)]="days"
                      [disabled]="working()"
                  /></label>
                </details>
              </div>
              <button
                class="button primary"
                [disabled]="working() || days === null || days < 0 || days > 365"
              >
                {{ working() ? 'Matching payments…' : 'Match payments' }}
              </button>
            </form>
          </details>
        }
      }
      <app-progress [state]="s" />
    } @else if (!error()) {
      <p role="status">Checking balances…</p>
    }
    @if (error()) {
      <div class="notice danger" role="alert">
        {{ error() }} <button class="button" (click)="refresh()">Refresh balances</button>
      </div>
    }
  `,
})
export class Guidance {
  readonly importing = input(false);
  private readonly id = workspaceId();
  readonly base = '/workspaces/' + this.id;
  private readonly api = inject(FinanceApi);
  private readonly router = inject(Router);
  private readonly key = new RequestKey();
  readonly state = signal<CurrentWork | null>(null);
  readonly task = computed(() => {
    const s = this.state();
    return s ? nextTask(s) : null;
  });
  readonly working = signal(false);
  readonly error = signal('');
  days: number | null = 30;
  automatic = true;
  constructor() {
    void this.refresh();
  }
  async refresh() {
    this.error.set('');
    this.state.set(null);
    try {
      const s = await this.api.current(this.id);
      this.days = s.windowDays;
      this.automatic = s.latestAutoReferences ?? true;
      this.state.set(s);
    } catch (e) {
      this.error.set(messageFor(e));
    }
  }
  async match() {
    if (this.working() || this.days === null || !Number.isInteger(this.days) || this.task() === 'check')
      return;
    this.working.set(true);
    this.error.set('');
    try {
      const run = await this.api.run(
        this.id,
        this.key.for([this.days, this.automatic]),
        this.days,
        this.automatic,
      );
      this.key.clear();
      await this.router.navigate([this.base, 'exceptions'], {
        queryParams: { view: 'current', run: run.id },
      });
    } catch (e) {
      this.error.set(messageFor(e));
    } finally {
      this.working.set(false);
    }
  }
}
@Component({
  imports: [Guidance],
  template: `<p class="eyebrow">Import → Match → Review</p>
    <app-guidance />`,
})
export class FinanceOverview {}

@Component({
  imports: [RouterLink],
  template: ` <section class="panel inset form-stack">
    <h2>Export your results</h2>
    <p>Choose a spreadsheet report. Each CSV reflects your workspace when you download it.</p>
    @for (report of reports; track report[0]) {
      <a class="report" [href]="url + '/reports/' + report[0] + '.csv'" download
        ><span
          ><strong>{{ report[1] }}</strong
          ><small>{{ report[2] }}</small></span
        >CSV ↓</a
      >
    }
    <p class="hint">
      Keep identifiers and very large amounts as text when importing into spreadsheets. Save financial
      reports somewhere private.
    </p>
    <p>For original matching reports and uploaded files, visit <a routerLink="../audit">History</a>.</p>
    <details>
      <summary>Technical downloads</summary>
      <p>
        <a [href]="url + '/export'" download>Export workspace (JSONL)</a> ·
        <a [href]="url + '/current-work?download=true'" download>Review status (JSON)</a>
      </p>
    </details>
    <p class="hint">These reports can’t restore your workspace. Back up the database separately.</p>
  </section>`,
})
export class Reports {
  readonly url = inject(FinanceApi).url(workspaceId());
  readonly reports = [
    ['summary', 'Financial summary', 'Payments and outstanding invoices by currency'],
    ['invoices', 'Invoice balances', 'See what each customer owes'],
    ['payments', 'Payment balances', 'Find money still available to apply'],
    ['allocations', 'Allocation history', 'Follow each payment, including reversals'],
    [
      'work',
      'Payments to review',
      'Check the records in each review group. Balances may repeat across issues.',
    ],
  ];
}
