import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  AbstractControl,
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators,
} from '@angular/forms';
import { Router, RouterLink } from '@angular/router';

import { messageFor, WorkspaceApi } from '../shared/api';

const MAX_BYTES = 2 * 1024 * 1024;

function fileError(control: AbstractControl<File | null>): Record<string, boolean> | null {
  const file = control.value;
  if (file && (!file.name.toLowerCase().endsWith('.csv') || file.size === 0 || file.size > MAX_BYTES)) {
    return { csv: true };
  }
  return null;
}

@Component({
  selector: 'app-import-run',
  imports: [ReactiveFormsModule, RouterLink],
  template: `
    <header class="page-header">
      <div>
        <h1>Import files</h1>
        <p>Start a reconciliation run from an invoice export and a payment export.</p>
      </div>
      <a class="button" routerLink="/runs">Run history</a>
    </header>
    <form class="import-grid" [formGroup]="form" (ngSubmit)="submit()">
      <section class="panel" aria-labelledby="upload-heading">
        <header class="panel-header"><h2 id="upload-heading">Source datasets</h2></header>
        <div class="inset form-stack">
          @for (field of datasets; track field.key) {
            <div class="file-field">
              <label [for]="field.key">{{ field.title }}</label>
              <input
                type="file"
                [id]="field.key"
                accept=".csv,text/csv"
                [disabled]="sending()"
                [attr.aria-describedby]="field.key + '-hint'"
                [attr.aria-invalid]="invalid(field.key)"
                (change)="choose(field.key, $event)"
              />
              @if (form.controls[field.key].value; as file) {
                <span class="mono">{{ file.name }} · {{ file.size }} bytes</span>
              }
              <span class="hint" [id]="field.key + '-hint'">UTF-8 CSV, up to 2 MiB</span>
              @if (invalid(field.key)) {
                <span class="field-error">{{
                  form.controls[field.key].errors?.['required']
                    ? 'Choose a CSV file.'
                    : 'Choose a nonempty CSV file no larger than 2 MiB.'
                }}</span>
              }
            </div>
          }
        </div>
      </section>
      <section class="panel" aria-labelledby="options-heading">
        <header class="panel-header"><h2 id="options-heading">Review settings</h2></header>
        <div class="inset form-stack">
          <label class="field"
            >Candidate window (days)
            <input type="number" formControlName="window" min="0" max="3652058" step="1" />
          </label>
          @if (form.controls.window.touched && form.controls.window.invalid) {
            <span class="field-error">Enter a whole number between 0 and 3,652,058.</span>
          }
          <label class="checkbox">
            <input type="checkbox" formControlName="ai" /> Ask Clerklet for AI suggestions on this run
          </label>
          <p class="hint">
            This earlier workflow may send descriptions, customer names and purchase orders to your
            configured AI provider to compare eligible matches, including on retries. Check permission
            and provider fees first. Suggestions never apply money.
          </p>
        </div>
      </section>
      <div class="form-footer">
        @if (failure()) {
          <p class="notice danger" role="alert">{{ failure() }}</p>
        }
        <button class="button primary" type="submit" [disabled]="sending()">
          {{ sending() ? 'Submitting…' : 'Start reconciliation' }}
        </button>
      </div>
    </form>
  `,
})
export class ImportRun {
  private readonly api = inject(WorkspaceApi);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private requestKey: string | null = null;

  readonly form = new FormGroup({
    invoices: new FormControl<File | null>(null, [Validators.required, fileError]),
    payments: new FormControl<File | null>(null, [Validators.required, fileError]),
    window: new FormControl(7, {
      nonNullable: true,
      validators: [
        Validators.required,
        Validators.min(0),
        Validators.max(3652058),
        Validators.pattern(/^\d+$/),
      ],
    }),
    ai: new FormControl(false, { nonNullable: true }),
  });

  readonly datasets = [
    { key: 'invoices', title: 'Invoice file' },
    { key: 'payments', title: 'Payment file' },
  ] as const;
  readonly sending = signal(false);
  readonly failure = signal('');

  constructor() {
    this.form.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      this.requestKey = null;
      this.failure.set('');
    });
  }

  choose(key: 'invoices' | 'payments', event: Event): void {
    const input = event.target as HTMLInputElement;
    this.form.controls[key].setValue(input.files?.[0] ?? null);
    this.form.controls[key].markAsTouched();
  }

  invalid(key: 'invoices' | 'payments'): boolean {
    const field = this.form.controls[key];
    return field.touched && field.invalid;
  }

  submit(): void {
    this.form.markAllAsTouched();
    if (this.form.invalid || this.sending()) {
      return;
    }
    const { invoices, payments, window, ai } = this.form.getRawValue();
    if (!invoices || !payments) {
      return;
    }

    this.requestKey ??= crypto.randomUUID();
    this.sending.set(true);
    this.failure.set('');
    this.form.disable({ emitEvent: false });
    this.api
      .submit(this.requestKey, invoices, payments, window, ai)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (run) => void this.router.navigate(['/runs', run.id]),
        error: (error: unknown) => {
          this.form.enable({ emitEvent: false });
          this.sending.set(false);
          this.failure.set(messageFor(error));
        },
      });
  }
}
