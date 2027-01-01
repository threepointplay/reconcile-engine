import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { Kind, Page } from '../shared/api';

export interface Workspace {
  id: string;
  name: string;
  revision: number;
  createdAt: string;
}

export interface RecentWorkspace extends Workspace {
  lastActivity: string;
  sample: boolean;
}
export interface Control {
  currency: string;
  invoiceTotal: string;
  outstanding: string;
  paymentTotal: string;
  unapplied: string;
  allocated: string;
  valid: boolean;
}

export interface Balance {
  id: string;
  kind: Kind;
  sourceNamespace: string;
  sourceId: string;
  customer: string | null;
  reference: string | null;
  date: string;
  currency: string;
  totalMinor: string;
  remainingMinor: string;
  status: string;
  importId: string;
  sourceRecord: number;
}

export interface AllocationLine {
  paymentId: string;
  invoiceId: string;
  amountMinor: string;
}

export interface PostedLine extends AllocationLine {
  paymentSourceId: string;
  invoiceSourceId: string;
  currency: string;
}

export interface BalancePreview {
  paymentReviewVersion: number;
  revision: number;
  balances: {
    id: string;
    kind: Kind;
    sourceId: string;
    currency: string;
    beforeMinor: string;
    afterMinor: string;
  }[];
}

export interface Settlement {
  id: string;
  type: string;
  actor: string;
  reason: string;
  reversesId: string | null;
  reversedBy: string | null;
  sourceExceptionId: string | null;
  createdAt: string;
  lines: PostedLine[];
}

export interface ImportPreview {
  headers: string[];
  mapping: Record<string, string>;
  sample: Record<string, string>[];
  issues: { record: number; code: string; message: string }[];
  records: number;
  accepted: number;
  duplicates: number;
  valid: boolean;
}

export interface ImportBatch {
  id: string;
  kind: Kind;
  sourceNamespace: string;
  filename: string;
  createdAt: string;
  result: ImportPreview;
}

export interface MatchRun {
  id: string;
  createdAt: string;
  windowDays: number;
  autoReferences: boolean;
  snapshot: {
    evaluatedRecords: number;
    automaticGroups: number;
    automaticAllocations: number;
    exceptions: number;
    recordLimitReached: boolean;
    controls: Control[];
  };
}

export interface Proposal {
  id: string | null;
  evidence: string;
  lines: AllocationLine[];
  decision: 'CONFIRM' | 'REJECT' | null;
}

export interface ExceptionCase {
  id: string;
  runId: string | null;
  sourceExceptionId?: string | null;
  status?: string;
  category: string;
  message: string;
  reviewState: string;
  related: Balance[];
  proposals: Proposal[];
}

interface Counts {
  total: number;
  actionable: number;
  blocked: number;
  unassessed: number;
  categories: Record<string, number>;
}

export interface PaymentDecision {
  id: string;
  paymentId: string;
  sourceId: string;
  sourceNamespace: string;
  customer: string | null;
  remainingMinor: string;
  currency: string;
  action: 'LEAVE' | 'REOPEN';
  actor: string;
  reason: string;
  createdAt: string;
}

export interface PaymentContext {
  payment: Balance;
  customer: string | null;
  invoices: number;
  openInvoices: number;
  token: string | null;
  reviewed: PaymentDecision | null;
}

export interface CurrentWork {
  reviewComplete: boolean;
  paymentContexts: Record<string, PaymentContext>;
  version: number;
  revision: number;
  asOf: string;
  imports: number;
  reviews: number;
  latestRunId: string | null;
  endingRevision: number | null;
  newRecordsSinceRun: boolean;
  latestAutoReferences: boolean | null;
  latestAutomaticAmounts: { currency: string; amountMinor: string }[];
  runCoverage: 'NO_RUN' | 'STALE' | 'LIMITED' | 'CURRENT';
  assessment: 'EMPTY' | 'LIMITED' | 'ASSESSED';
  windowDays: number;
  counts: Counts;
  progress: {
    control: Control;
    payments: Record<string, number>;
    invoices: Record<string, number>;
    counts: Counts;
  }[];
  conditions: ExceptionCase[];
}

export function balanceConflict(error: unknown): boolean {
  return (
    error instanceof HttpErrorResponse &&
    error.status === 409 &&
    ['STALE_PREVIEW', 'INSUFFICIENT_BALANCE', 'PROPOSAL_REVIEWED', 'REVIEW_CLOSED'].includes(
      error.error?.code,
    )
  );
}

// Optional browser preferences only. Keep drafts, reasons, balances and receipts in memory.
export function preference(key: string, value?: string) {
  try {
    if (value !== undefined) localStorage.setItem('clerklet.' + key, value);
    return localStorage.getItem('clerklet.' + key) ?? '';
  } catch {
    return '';
  }
}
@Injectable({ providedIn: 'root' })
export class AllocationContext {
  private reviewer = '';
  private workspace = '';
  begin(id: string) {
    this.workspace = id;
    this.reviewer = preference('reviewer.' + id);
  }
  get operator() {
    return this.reviewer;
  }
  set operator(name: string) {
    this.reviewer = name;
    if (this.workspace) preference('reviewer.' + this.workspace, name);
  }
  notice = '';
  queue?: {
    workspace: string;
    selected: string;
    search: string;
    state: string;
    page: number;
    scroll: number;
  };
  readonly mappings = new Map<string, Record<string, string>>();
  editor?: {
    caseId: string;
    basis: string;
    actor: string;
    reason: string;
    lines: { payment: string; invoice: string; amount: string }[];
    records: Balance[];
  };
  draft?: { workspace: string; caseId: string; actor: string; reason: string };
  receipt?: { workspace: string; settlement: Pick<Settlement, 'lines'>; balances: BalancePreview };
}

export type ReviewAction = 'CONFIRM' | 'REJECT' | 'DISMISS';

export interface AdvisoryRank {
  mode: 'off' | 'mock' | 'live';
  status: 'disabled' | 'recommended' | 'unavailable' | 'abstained';
  reason: string | null;
  ranked: string[];
  model: string | null;
  latencyMs: number | null;
  inputTokens: number | null;
  outputTokens: number | null;
}

export interface ReviewCommand {
  paymentReviewVersion?: number;
  proposalId: string | null;
  action: ReviewAction;
  actor: string;
  reason: string;
  expectedRevision: number | null;
}

export interface Decision extends Omit<ReviewCommand, 'expectedRevision'> {
  id: string;
  exceptionId: string;
  settlementId: string | null;
  resultingState: string;
  createdAt: string;
}

export function workspaceId(): string {
  return inject(ActivatedRoute).parent?.snapshot.paramMap.get('workspaceId') ?? '';
}

export class RequestKey {
  private signature?: string;
  private key = '';

  for(payload: unknown): string {
    const signature = JSON.stringify(payload);
    if (signature !== this.signature || !this.key) {
      this.signature = signature;
      this.key = crypto.randomUUID();
    }
    return this.key;
  }

  clear(): void {
    this.key = '';
  }
}

@Injectable({ providedIn: 'root' })
export class FinanceApi {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/v4/workspaces';
  url(id: string): string {
    return `${this.base}/${id}`;
  }

  workspaces(page = 0, archived = false) {
    return this.http.get<Page<RecentWorkspace>>(this.base + '/recent', {
      params: archived ? { page, archived } : { page },
    });
  }

  manage(item: Workspace, action: 'RENAME' | 'ARCHIVE' | 'UNARCHIVE', name?: string) {
    return firstValueFrom(
      this.http.post<void>(this.url(item.id) + '/directory', {
        action,
        expectedName: item.name,
        revision: item.revision,
        name,
      }),
    );
  }

  create(requestId: string, name: string) {
    return firstValueFrom(this.http.post<Workspace>(this.base, { requestId, name }));
  }

  demo() {
    return firstValueFrom(this.http.post<Workspace>(`${this.base}/demo`, {}));
  }

  workspace(id: string) {
    return firstValueFrom(this.http.get<Workspace>(this.url(id)));
  }

  current(id: string) {
    return firstValueFrom(this.http.get<CurrentWork>(this.url(id) + '/current-work'));
  }

  sources(id: string) {
    return firstValueFrom(this.http.get<string[]>(this.url(id) + '/sources'));
  }
  eligible(id: string, payment: string, page: number) {
    return firstValueFrom(
      this.http.get<Page<Balance>>(this.url(id) + '/payments/' + payment + '/invoices', {
        params: { page },
      }),
    );
  }
  paymentHistory(id: string, page: number, payment?: string) {
    return firstValueFrom(
      this.http.get<Page<PaymentDecision>>(this.url(id) + '/payment-reviews', {
        params: payment ? { payment, page } : { page },
      }),
    );
  }
  paymentDecision(
    id: string,
    payment: string,
    requestId: string,
    command: { token: string; actor: string; reason: string; action: PaymentDecision['action'] },
  ) {
    return firstValueFrom(
      this.http.post<PaymentDecision>(this.url(id) + '/payments/' + payment + '/reviews', {
        requestId,
        ...command,
      }),
    );
  }

  controls(id: string) {
    return firstValueFrom(this.http.get<Control[]>(`${this.url(id)}/controls`));
  }

  register(id: string, kind: Kind, search: string, status: string, currency: string, page: number) {
    return firstValueFrom(
      this.http.get<{ records: Page<Balance>; applied: Record<string, string> }>(
        this.url(id) + '/register',
        { params: { kind, search, status, currency, page } },
      ),
    );
  }
  records(id: string, kind: Kind, search = '', status = '', page = 0) {
    return firstValueFrom(
      this.http.get<Page<Balance>>(`${this.url(id)}/records`, {
        params: { kind, search, status, page },
      }),
    );
  }

  record(id: string, record: string, page = 0) {
    return firstValueFrom(
      this.http.get<{ balance: Balance; history: Page<Settlement> }>(
        `${this.url(id)}/records/${record}`,
        { params: { page } },
      ),
    );
  }

  imports(id: string, page = 0) {
    return firstValueFrom(
      this.http.get<Page<ImportBatch>>(`${this.url(id)}/imports`, { params: { page } }),
    );
  }

  previewImport(id: string, file: File, kind: Kind, namespace: string, mapping: Record<string, string>) {
    return firstValueFrom(
      this.http.post<ImportPreview>(
        `${this.url(id)}/imports/preview`,
        this.csv(file, kind, namespace, mapping),
      ),
    );
  }

  import(
    id: string,
    key: string,
    file: File,
    kind: Kind,
    namespace: string,
    mapping: Record<string, string>,
  ) {
    return firstValueFrom(
      this.http.post<ImportBatch>(`${this.url(id)}/imports`, this.csv(file, kind, namespace, mapping), {
        headers: { 'Idempotency-Key': key },
      }),
    );
  }

  balances(id: string, ids: string[]) {
    return firstValueFrom(this.http.post<Balance[]>(this.url(id) + '/allocations/balances', ids));
  }

  preview(id: string, lines: AllocationLine[]) {
    return firstValueFrom(this.http.post<BalancePreview>(`${this.url(id)}/allocations/preview`, lines));
  }

  allocate(
    id: string,
    requestId: string,
    expectedRevision: number,
    lines: AllocationLine[],
    actor: string,
    reason: string,
    sourceExceptionId: string | null = null,
    paymentReviewVersion?: number,
  ) {
    return firstValueFrom(
      this.http.post<Settlement>(`${this.url(id)}/allocations`, {
        requestId,
        sourceExceptionId,
        paymentReviewVersion,
        expectedRevision,
        lines,
        actor,
        reason,
      }),
    );
  }

  allocations(id: string, page = 0) {
    return firstValueFrom(
      this.http.get<Page<Settlement>>(`${this.url(id)}/allocations`, { params: { page } }),
    );
  }

  reversalPreview(id: string, operation: string) {
    return firstValueFrom(
      this.http.get<BalancePreview>(this.url(id) + '/allocations/' + operation + '/reverse/preview'),
    );
  }
  reverse(
    id: string,
    operation: string,
    requestId: string,
    actor: string,
    reason: string,
    expectedRevision: number,
  ) {
    return firstValueFrom(
      this.http.post<Settlement>(`${this.url(id)}/allocations/${operation}/reverse`, {
        requestId,
        expectedRevision,
        actor,
        reason,
      }),
    );
  }

  runs(id: string, page = 0) {
    return firstValueFrom(this.http.get<Page<MatchRun>>(`${this.url(id)}/runs`, { params: { page } }));
  }

  run(id: string, requestId: string, windowDays: number, autoReferences: boolean) {
    return firstValueFrom(
      this.http.post<MatchRun>(`${this.url(id)}/runs`, { requestId, windowDays, autoReferences }),
    );
  }

  getRun(id: string, run: string) {
    return firstValueFrom(this.http.get<MatchRun>(`${this.url(id)}/runs/${run}`));
  }

  exceptions(id: string, run: string, state: string, search: string, page = 0) {
    return firstValueFrom(
      this.http.get<Page<ExceptionCase>>(`${this.url(id)}/runs/${run}/exceptions`, {
        params: { state, search, page },
      }),
    );
  }

  review(id: string, exception: string, requestId: string, command: ReviewCommand) {
    return firstValueFrom(
      this.http.post<Decision>(`${this.url(id)}/exceptions/${exception}/reviews`, {
        requestId,
        ...command,
      }),
    );
  }

  decisions(id: string, page = 0) {
    return firstValueFrom(
      this.http.get<Page<Decision>>(`${this.url(id)}/reviews`, { params: { page } }),
    );
  }

  mode(id: string) {
    return firstValueFrom(
      this.http.get<{ mode: 'mock' | 'live' | 'off' | 'unavailable' }>(this.url(id) + '/advice-mode'),
    );
  }

  advice(id: string, exception: string, mode: string) {
    return firstValueFrom(
      this.http.post<AdvisoryRank>(
        `${this.url(id)}/exceptions/${exception}/advice`,
        {},
        {
          headers: { 'X-Clerklet-Advice-Mode': mode },
        },
      ),
    );
  }

  private csv(file: File, kind: Kind, namespace: string, mapping: Record<string, string>): FormData {
    const data = new FormData();
    data.set('file', file);
    data.set('kind', kind);
    data.set('namespace', namespace);
    data.set('mapping', JSON.stringify(mapping));
    return data;
  }
}
