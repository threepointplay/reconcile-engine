import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { catchError, map, Observable, of, startWith } from 'rxjs';

export type JobStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED';
export type Kind = 'invoice' | 'payment';
export type ReviewState = 'OPEN' | 'REVIEWED' | 'DEFERRED' | 'NEEDS_EVIDENCE';
export type ReviewAction =
  | 'CONFIRM_ASSOCIATION'
  | 'REJECT_CANDIDATE'
  | 'DEFER'
  | 'REQUEST_EVIDENCE'
  | 'REOPEN'
  | 'NOTE'
  | 'APPLY_EXACT_MATCH';

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
}

export interface Run {
  id: string;
  jobId: string;
  status: JobStatus;
  attempt: number;
  createdAt: string;
  finishedAt: string | null;
  reviewWindowDays: number;
  aiEnabled: boolean;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface Artifact {
  filename: string;
  sha256: string;
  bytes: number;
}

export interface Dataset extends Artifact {
  kind: Kind;
}

export interface RunDetail {
  run: Run;
  inputs: Dataset[];
  artifacts: Artifact[];
  exceptionCount: number;
  resultVersion: number | null;
  resultSha256: string | null;
}

export interface Control {
  kind: Kind;
  currency: string | null;
  rawMinor: string | null;
  acceptedMinor: string;
  invalidMinor: string;
  duplicateMinor: string;
  originalConfirmedMinor: string | null;
  originalUnresolvedMinor: string | null;
  resolutionMinor: string | null;
  confirmedMinor: string | null;
  unresolvedMinor: string | null;
  rawRecords: number;
  rawUnquantifiedRecords: number;
  acceptedRecords: number;
  invalidRecords: number;
  duplicateRecords: number;
}

export interface Summary {
  metrics: Record<string, number>;
  controls: Control[];
  exceptionCategories: Record<string, number>;
  financialResolutions: number;
}

export interface ExceptionItem {
  id: string;
  kind: Kind;
  sourceRow: number;
  recordId: string | null;
  category: string;
  explanation: string;
  currency: string | null;
  amountMinor: string | null;
  reviewState: ReviewState;
  version: number;
  allocated: boolean;
}

export interface Candidate {
  invoiceSourceRow: number;
  invoiceId: string;
  currency: string;
  amountMinor: string;
  dateDistanceDays: number;
  candidateCount: number;
  available: boolean;
  invoice: {
    customer_id: string;
    invoice_date: string;
    status: string;
    outstanding_minor: string;
  };
}

export interface Advisory {
  status: string;
  reason: string;
  rank: number | null;
  invoiceSourceRow: number | null;
  evidence: Record<string, string>[] | null;
  discrepancies: string | null;
  model: string | null;
  promptVersion: string;
}

export interface Resolution {
  id: string;
  decisionId: string;
  invoiceSourceRow: number;
  currency: string;
  amountMinor: string;
}

export interface ExceptionDetail {
  item: ExceptionItem;
  original: {
    invoice_reference: string | null;
    related_invoice_id: string | null;
    raw_amount: string | null;
    raw_currency: string | null;
    validation_error: string | null;
    raw_record: { fields: Record<string, string>; extra_fields: string[] };
  };
  candidates: Candidate[];
  advisory: Advisory[];
  resolution: Resolution | null;
}

export interface ReviewCommand {
  requestId: string;
  action: ReviewAction;
  expectedVersion: number;
  actor: string;
  reason: string;
  invoiceSourceRow: number | null;
}

export interface Decision {
  id: string;
  exceptionId: string;
  actor: string;
  occurredAt: string;
  action: ReviewAction;
  reason: string;
  invoiceSourceRow: number | null;
  previousState: ReviewState;
  resultingState: ReviewState;
  version: number;
  resolutionId: string | null;
}

export interface AuditEvent {
  id: number;
  exceptionId: string | null;
  resolutionId: string | null;
  occurredAt: string;
  actor: string;
  type: string;
  details: {
    jobId?: string;
    attempt?: number;
    code?: string;
    action?: ReviewAction;
    reason?: string;
    previousState?: ReviewState;
    resultingState?: ReviewState;
    amountMinor?: string;
    currency?: string;
  };
}

export interface ExceptionFilter {
  search: string;
  category: string;
  state: ReviewState | '';
  kind: Kind | '';
  allocated: 'true' | 'false' | '';
}

export type Loadable<T> =
  | { state: 'loading' }
  | { state: 'ready'; value: T }
  | { state: 'error'; message: string };

export function load<T>(source: Observable<T>): Observable<Loadable<T>> {
  return source.pipe(
    map((value): Loadable<T> => ({ state: 'ready', value })),
    startWith({ state: 'loading' } as const),
    catchError((error: unknown) => of({ state: 'error', message: messageFor(error) } as const)),
  );
}

export function messageFor(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const detail = error.error?.detail;
    if (typeof detail === 'string' && detail) {
      return detail;
    }
    if (error.status === 0) {
      return 'The workspace API could not be reached. Check the connection and try again.';
    }
  }
  return 'The workspace could not complete the request. Try again.';
}

/** Typed same-origin transport for the local workspace API. */
@Injectable({ providedIn: 'root' })
export class WorkspaceApi {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/v1';

  submit(
    key: string,
    invoices: File,
    payments: File,
    window: number,
    aiEnabled: boolean,
  ): Observable<Run> {
    const files = new FormData();
    files.set('invoices', invoices);
    files.set('payments', payments);
    files.set('reviewWindowDays', String(window));
    files.set('aiEnabled', String(aiEnabled));

    return this.http.post<Run>(`${this.base}/runs`, files, { headers: { 'Idempotency-Key': key } });
  }

  runs(page: number, status: JobStatus | '', size = 15): Observable<Page<Run>> {
    return this.http.get<Page<Run>>(`${this.base}/runs`, {
      params: this.params(page, size, { status }),
    });
  }

  run(id: string): Observable<RunDetail> {
    return this.http.get<RunDetail>(this.runUrl(id));
  }

  summary(id: string): Observable<Summary> {
    return this.http.get<Summary>(`${this.runUrl(id)}/summary`);
  }

  exceptions(id: string, filter: ExceptionFilter, page: number): Observable<Page<ExceptionItem>> {
    return this.http.get<Page<ExceptionItem>>(`${this.runUrl(id)}/exceptions`, {
      params: this.params(page, 12, { ...filter }),
    });
  }

  exception(run: string, id: string): Observable<ExceptionDetail> {
    return this.http.get<ExceptionDetail>(this.exceptionUrl(run, id));
  }

  decisions(run: string, id: string, page: number): Observable<Page<Decision>> {
    return this.http.get<Page<Decision>>(`${this.exceptionUrl(run, id)}/decisions`, {
      params: this.params(page, 10),
    });
  }

  review(run: string, id: string, command: ReviewCommand): Observable<Decision> {
    return this.http.post<Decision>(`${this.exceptionUrl(run, id)}/decisions`, command);
  }

  audit(run: string, page: number): Observable<Page<AuditEvent>> {
    return this.http.get<Page<AuditEvent>>(`${this.runUrl(run)}/audit`, {
      params: this.params(page, 20),
    });
  }

  artifact(run: string, name: string): string {
    return `${this.runUrl(run)}/artifacts/${encodeURIComponent(name)}`;
  }

  input(run: string, kind: Kind): string {
    return `${this.runUrl(run)}/inputs/${kind}`;
  }

  private runUrl(id: string): string {
    return `${this.base}/runs/${encodeURIComponent(id)}`;
  }

  private exceptionUrl(run: string, id: string): string {
    return `${this.runUrl(run)}/exceptions/${encodeURIComponent(id)}`;
  }

  private params(page: number, size: number, filters: Record<string, string> = {}): HttpParams {
    let params = new HttpParams().set('page', page).set('size', size);
    for (const [key, value] of Object.entries(filters)) {
      if (value) {
        params = params.set(key, value);
      }
    }
    return params;
  }
}
