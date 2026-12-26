import { DatePipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { Kind, messageFor, Page } from '../shared/api';
import { Pagination } from '../shared/presentation';
import { FinanceApi, ImportBatch, ImportPreview, RequestKey, workspaceId } from './finance-api';

@Component({
  imports: [DatePipe, FormsModule, Pagination],
  template: `
    <section class="panel" aria-labelledby="csv-heading">
      <div class="panel-header"><h2 id="csv-heading">Import CSV</h2></div>
      <form class="inset form-stack" (ngSubmit)="preview()">
        <div class="field-grid">
          <label class="field"
            >Record type
            <select name="kind" [ngModel]="kind()" (ngModelChange)="setKind($event)">
              <option value="invoice">Invoices</option>
              <option value="payment">Payments</option>
            </select>
          </label>
          <label class="field"
            >Source namespace
            <input
              name="namespace"
              maxlength="80"
              required
              [ngModel]="namespace"
              (ngModelChange)="namespace = $event; verified.set(false)"
            />
          </label>
        </div>
        <p class="hint">
          Use the same namespace for exports from one source. Invoice amounts must be the original
          totals.
        </p>
        <label class="file-field"
          >CSV file
          <input type="file" accept=".csv,text/csv" (change)="choose($event)" />
        </label>
        @if (result(); as data) {
          <fieldset class="finance-fieldset">
            <legend>Column mapping</legend>
            <div class="field-grid">
              @for (field of fields(); track field.key) {
                <label class="field">
                  <span [id]="'mapping-' + field.key">{{ field.label }}</span>
                  <select
                    [name]="field.key"
                    [attr.aria-labelledby]="'mapping-' + field.key"
                    [ngModel]="mapping[field.key] || ''"
                    (ngModelChange)="setMapping(field.key, $event)"
                  >
                    <option value="">{{ field.optional ? 'Skip column' : 'Choose a column' }}</option>
                    @for (header of data.headers; track header) {
                      <option [value]="header">{{ header }}</option>
                    }
                  </select>
                </label>
              }
            </div>
          </fieldset>
          <details>
            <summary>Source preview</summary>
            <div class="table-scroll">
              <table>
                <thead>
                  <tr>
                    @for (header of data.headers; track header) {
                      <th scope="col">{{ header }}</th>
                    }
                  </tr>
                </thead>
                <tbody>
                  @for (row of data.sample; track $index) {
                    <tr>
                      @for (header of data.headers; track header) {
                        <td>{{ row[header] }}</td>
                      }
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          </details>
          @if (verified()) {
            <p role="status">
              {{ data.records }} records · {{ data.accepted }} new · {{ data.duplicates }} duplicates
            </p>
            @if (data.issues.length) {
              <div class="notice danger" role="alert">
                <ul>
                  @for (issue of data.issues; track $index) {
                    <li>Record {{ issue.record }}. {{ issue.message }}</li>
                  }
                </ul>
              </div>
            }
          }
        }
        <div class="finance-actions">
          <button type="submit" class="button" [disabled]="busy() || !file || !namespace.trim()">
            Validate preview
          </button>
          @if (verified()) {
            <button class="button primary" type="button" [disabled]="busy()" (click)="commit()">
              {{ result()?.valid ? 'Import batch' : 'Record rejected batch' }}
            </button>
          }
          @if (busy()) {
            <span role="status">Processing CSV…</span>
          }
        </div>
        @if (error()) {
          <p class="notice danger" role="alert">{{ error() }}</p>
        }
        @if (saved()) {
          <p class="notice success" role="status">{{ saved() }}</p>
        }
      </form>
    </section>
    <section class="panel" aria-labelledby="batch-heading">
      <div class="panel-header"><h2 id="batch-heading">Import history</h2></div>
      @if (batches(); as data) {
        @if (data.items.length) {
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">Source</th>
                  <th scope="col">Namespace</th>
                  <th scope="col">Type</th>
                  <th scope="col">Imported</th>
                  <th scope="col">Duplicate</th>
                  <th scope="col">Status</th>
                  <th scope="col">Received</th>
                </tr>
              </thead>
              <tbody>
                @for (batch of data.items; track batch.id) {
                  <tr>
                    <td>
                      <a [href]="api.url(id) + '/imports/' + batch.id + '/source'" download>{{
                        batch.filename
                      }}</a>
                    </td>
                    <td>{{ batch.sourceNamespace }}</td>
                    <td>{{ batch.kind }}</td>
                    <td>{{ batch.result.accepted }}</td>
                    <td>{{ batch.result.duplicates }}</td>
                    <td>
                      @if (batch.result.valid) {
                        Accepted
                      } @else {
                        <details>
                          <summary>Rejected</summary>
                          @for (issue of batch.result.issues; track $index) {
                            <p class="hint">Record {{ issue.record }}. {{ issue.message }}</p>
                          }
                        </details>
                      }
                    </td>
                    <td>{{ batch.createdAt | date: 'medium' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <app-pagination
            [page]="data.page"
            [size]="data.size"
            [total]="data.total"
            (pageChange)="history($event)"
          />
        } @else {
          <p class="inset hint">No import batches yet.</p>
        }
      } @else {
        <p class="inset hint" role="status">Loading imports…</p>
      }
    </section>
  `,
})
export class FinanceImport {
  protected readonly api = inject(FinanceApi);
  private readonly key = new RequestKey();
  readonly id = workspaceId();
  readonly kind = signal<Kind>('invoice');
  readonly result = signal<ImportPreview | null>(null);
  readonly batches = signal<Page<ImportBatch> | null>(null);
  readonly verified = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly saved = signal('');
  readonly fields = computed(() => {
    const invoice = this.kind() === 'invoice';
    return [
      { key: `${this.kind()}_id`, label: 'Stable source ID' },
      { key: `${this.kind()}_date`, label: 'Record date' },
      { key: 'amount', label: 'Original amount' },
      { key: 'currency', label: 'Currency' },
      { key: 'customer_id', label: 'Customer ID', optional: !invoice },
      ...(invoice ? [] : [{ key: 'invoice_reference', label: 'Invoice reference', optional: true }]),
    ];
  });
  namespace = 'books';
  file?: File;
  mapping: Record<string, string> = {};

  constructor() {
    void this.history(0);
  }

  setKind(kind: Kind) {
    this.kind.set(kind);
    this.reset();
  }

  choose(event: Event) {
    this.file = (event.target as HTMLInputElement).files?.[0];
    this.reset();
  }

  setMapping(key: string, value: string) {
    this.mapping = { ...this.mapping, [key]: value };
    this.verified.set(false);
  }

  async preview() {
    if (!this.file) return;
    const file = this.file;
    const kind = this.kind();
    const namespace = this.namespace;
    const mapping = this.mapping;
    this.busy.set(true);
    this.error.set('');
    this.saved.set('');
    this.verified.set(false);
    try {
      const data = await this.api.previewImport(this.id, file, kind, namespace, mapping);
      if (
        file !== this.file ||
        kind !== this.kind() ||
        namespace !== this.namespace ||
        mapping !== this.mapping
      )
        return;
      this.result.set(data);
      this.mapping = { ...data.mapping, ...this.mapping };
      this.verified.set(true);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  async commit() {
    if (!this.file || !this.verified()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const key = this.key.for([this.kind(), this.namespace, this.mapping]);
      const batch = await this.api.import(
        this.id,
        key,
        this.file,
        this.kind(),
        this.namespace,
        this.mapping,
      );
      this.key.clear();
      this.verified.set(false);
      this.saved.set(
        batch.result.valid
          ? `${batch.result.accepted} ${batch.result.accepted === 1 ? 'record' : 'records'} imported. ${batch.result.duplicates} ${batch.result.duplicates === 1 ? 'duplicate' : 'duplicates'} skipped.`
          : 'Rejected batch recorded. Review its issues in import history.',
      );
      await this.history(0);
    } catch (error) {
      this.error.set(messageFor(error));
    } finally {
      this.busy.set(false);
    }
  }

  async history(page: number) {
    try {
      this.batches.set(await this.api.imports(this.id, page));
    } catch (error) {
      this.error.set(messageFor(error));
    }
  }

  private reset() {
    this.result.set(null);
    this.verified.set(false);
    this.mapping = {};
    this.error.set('');
    this.saved.set('');
    this.key.clear();
  }
}
