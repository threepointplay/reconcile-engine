import { AsyncPipe, DatePipe, KeyValuePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { BehaviorSubject, combineLatest, switchMap } from 'rxjs';

import { Candidate, ExceptionDetail, load, messageFor, ReviewAction, WorkspaceApi } from '../shared/api';
import { LabelPipe, MinorPipe, Pagination, reviewActions, Status } from '../shared/presentation';

@Component({
  selector: 'app-exception-case',
  imports: [
    AsyncPipe,
    DatePipe,
    KeyValuePipe,
    LabelPipe,
    MinorPipe,
    Pagination,
    ReactiveFormsModule,
    Status,
  ],
  templateUrl: './exception-case.html',
})
export class ExceptionCase {
  private readonly api = inject(WorkspaceApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly refresh = new BehaviorSubject<void>(undefined);
  private requestKey: string | null = null;

  readonly runId = input.required<string>();
  readonly exceptionId = input.required<string>();
  readonly reviewed = output<void>();
  readonly failure = signal('');
  readonly success = signal('');
  readonly sending = signal(false);
  readonly conflict = signal(false);
  readonly historyPage = new BehaviorSubject(0);
  readonly actionNames = reviewActions;

  readonly form = new FormGroup({
    actor: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required, Validators.maxLength(120)],
    }),
    action: new FormControl<ReviewAction | ''>('', {
      nonNullable: true,
      validators: Validators.required,
    }),
    invoice: new FormControl<number | null>(null),
    reason: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required, Validators.maxLength(2000)],
    }),
    authorize: new FormControl(false, { nonNullable: true }),
  });

  private readonly identity$ = combineLatest([toObservable(this.runId), toObservable(this.exceptionId)]);
  readonly details$ = combineLatest([this.identity$, this.refresh]).pipe(
    switchMap(([[run, id]]) => load(this.api.exception(run, id))),
  );
  readonly history$ = combineLatest([this.identity$, this.historyPage, this.refresh]).pipe(
    switchMap(([[run, id], page]) => load(this.api.decisions(run, id, page))),
  );

  constructor() {
    this.form.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      this.requestKey = null;
      if (!this.conflict()) {
        this.failure.set('');
      }
    });
  }

  actions(detail: ExceptionDetail): ReviewAction[] {
    if (detail.item.allocated) {
      return ['NOTE'];
    }
    if (detail.item.reviewState === 'REVIEWED') {
      return ['REOPEN', 'NOTE'];
    }

    const candidates: ReviewAction[] = detail.candidates.length
      ? ['CONFIRM_ASSOCIATION', 'REJECT_CANDIDATE']
      : [];
    if (detail.candidates.some((candidate) => candidate.available)) {
      candidates.push('APPLY_EXACT_MATCH');
    }
    if (detail.item.reviewState !== 'OPEN') {
      candidates.push('REOPEN');
    }
    return [...candidates, 'DEFER', 'REQUEST_EVIDENCE', 'NOTE'];
  }

  candidateRequired(): boolean {
    return ['CONFIRM_ASSOCIATION', 'REJECT_CANDIDATE', 'APPLY_EXACT_MATCH'].includes(
      this.form.controls.action.value,
    );
  }

  availableCandidates(detail: ExceptionDetail): Candidate[] {
    return this.form.controls.action.value === 'APPLY_EXACT_MATCH'
      ? detail.candidates.filter((candidate) => candidate.available)
      : detail.candidates;
  }

  resetCandidate(): void {
    this.form.controls.invoice.reset();
    this.form.controls.authorize.reset();
  }

  refreshEvidence(): void {
    this.conflict.set(false);
    this.failure.set('');
    this.requestKey = null;
    this.form.controls.action.reset();
    this.resetCandidate();
    this.refresh.next();
    this.reviewed.emit();
  }

  submit(detail: ExceptionDetail): void {
    this.form.markAllAsTouched();
    const { actor, action, reason, invoice, authorize } = this.form.getRawValue();
    if (this.sending() || this.conflict()) {
      return;
    }

    if (
      this.form.invalid ||
      !actor.trim() ||
      !reason.trim() ||
      !action ||
      (this.candidateRequired() && invoice === null) ||
      (action === 'APPLY_EXACT_MATCH' && !authorize)
    ) {
      this.failure.set('Enter an operator ID and reason, then complete the selected action.');
      return;
    }

    this.requestKey ??= crypto.randomUUID();
    this.failure.set('');
    this.success.set('');
    this.sending.set(true);
    this.form.disable({ emitEvent: false });
    this.api
      .review(this.runId(), this.exceptionId(), {
        requestId: this.requestKey,
        action,
        expectedVersion: detail.item.version,
        actor: actor.trim(),
        reason: reason.trim(),
        invoiceSourceRow: this.candidateRequired() ? invoice : null,
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: () => {
          this.form.enable({ emitEvent: false });
          this.form.reset({ actor });
          this.sending.set(false);
          this.success.set(
            action === 'APPLY_EXACT_MATCH' ? 'Exact settlement committed.' : 'Review decision recorded.',
          );
          this.historyPage.next(0);
          this.refresh.next();
          this.reviewed.emit();
        },
        error: (error: unknown) => {
          this.form.enable({ emitEvent: false });
          this.sending.set(false);
          this.failure.set(messageFor(error));
          this.conflict.set(error instanceof HttpErrorResponse && error.status === 409);
        },
      });
  }
}
