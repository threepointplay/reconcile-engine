import { Component, inject, signal, ChangeDetectorRef } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Kind, messageFor } from '../shared/api';
import {
  AllocationContext,
  preference,
  FinanceApi,
  ImportPreview,
  RequestKey,
  workspaceId,
} from './finance-api';
import { Guidance } from './persistent-workspace';

class FileSlot {
  constructor(readonly kind: Kind) {}
  readonly request = new RequestKey();
  file?: File;
  mapping: Record<string, string> = {};
  preview?: ImportPreview;
  recorded = false;
  checking = false;
  expanded = false;
  saved = '';
  error = '';
  version = 0;
  get fields() {
    const invoice = this.kind === 'invoice';
    return [
      { key: this.kind + '_id', label: invoice ? 'Invoice number' : 'Payment ID' },
      { key: this.kind + '_date', label: 'Date' },
      { key: 'amount', label: 'Amount' },
      { key: 'currency', label: 'Currency' },
      { key: 'customer_id', label: 'Customer', optional: !invoice },
      ...(invoice ? [] : [{ key: 'invoice_reference', label: 'Invoice reference', optional: true }]),
    ];
  }
  get needsMapping() {
    return this.preview?.issues.some((i) => i.code === 'INVALID_MAPPING');
  }
  get ready() {
    return !!this.preview?.valid && !this.checking;
  }
}

@Component({
  imports: [FormsModule, RouterLink, Guidance],
  template: `
    <div class="section-heading">
      <div>
        <h2>Bring in your records</h2>
        <p>
          Choose one or both CSV files. Each file saves separately. Use original totals, even for partly
          paid invoices. Clerklet subtracts payments for you.
        </p>
      </div>
      <a routerLink="../audit" fragment="imports">Import history</a>
    </div>
    @if (!loaded()) {
      @if (sourceError()) {
        <p role="alert">
          {{ sourceError() }} <button class="button" (click)="loadSources()">Try again</button>
        </p>
      } @else {
        <p role="status">Checking import settings…</p>
      }
    } @else {
      <details class="filter-panel" [open]="sourceChoiceRequired">
        <summary>Advanced import options · {{ source || 'Choose a source' }}</summary>
        <div class="source-line">
          <label class="field"
            >Source<input
              list="known-sources"
              maxlength="80"
              [disabled]="saving()"
              [ngModel]="source"
              (ngModelChange)="changeSource($event)"
              (blur)="recheck()"
          /></label>
          <datalist id="known-sources">
            @for (name of sources; track name) {
              <option [value]="name"></option>
            }
          </datalist>
          <p class="hint">
            Keep the same source and unique numbers for repeat imports. Changing the source can create
            duplicates.<br />Use YYYY-MM-DD dates, positive amounts with up to two decimals and CAD or
            USD.
          </p>
        </div>
      </details>
      <div class="detail-grid" [class.imported]="finished()">
        @for (slot of slots; track slot.kind) {
          <section class="panel inset form-stack" [attr.aria-label]="slot.kind + ' import'">
            <h3>{{ slot.kind === 'invoice' ? 'Invoices' : 'Payments' }}</h3>
            <label class="drop" (dragover)="$event.preventDefault()" (drop)="drop(slot, $event)">
              <input
                class="sr-only"
                type="file"
                accept=".csv,text/csv"
                [attr.aria-label]="slot.kind === 'invoice' ? 'Invoice file' : 'Payment file'"
                [disabled]="saving()"
                (change)="choose(slot, picker.files); picker.value = ''"
                #picker
              />
              <strong>{{ slot.file?.name || 'Choose a CSV file' }}</strong>
              <span>{{ slot.file ? 'Click or drop to replace' : 'or drop it here · up to 2 MiB' }}</span>
            </label>
            @if (slot.file) {
              <button class="link" [disabled]="saving()" (click)="choose(slot, null)">
                Remove file
              </button>
            }
            @if (slot.checking) {
              <p role="status">Checking your file…</p>
            }
            @if (slot.preview; as data) {
              @if (slot.needsMapping) {
                <p role="status">
                  Let’s line up the headings. Choose a different column for each required field.
                </p>
              } @else if (!slot.checking) {
                <p role="status">
                  {{ data.records }} {{ data.records === 1 ? 'record' : 'records' }} ·
                  {{ data.accepted }} new · {{ data.duplicates }}
                  {{ data.duplicates === 1 ? 'duplicate' : 'duplicates' }}
                </p>
              }
              <details [open]="slot.expanded">
                <summary>Check columns and examples</summary>
                <p class="hint">
                  Required unless marked optional. Check any skipped fields before importing.
                </p>
                @for (field of slot.fields; track field.key) {
                  <label class="map-line"
                    ><span>{{ field.label }}{{ field.optional ? ' (optional)' : '' }}</span>
                    <select
                      [disabled]="saving()"
                      [attr.aria-label]="field.label"
                      [ngModel]="slot.mapping[field.key] || ''"
                      (ngModelChange)="map(slot, field.key, $event)"
                    >
                      <option value="">{{ field.optional ? 'Skip column' : 'Choose column' }}</option>
                      @for (header of data.headers; track header) {
                        <option [value]="header">{{ header }}</option>
                      }
                    </select>
                    <small aria-hidden="true">{{
                      data.sample[0]?.[slot.mapping[field.key]] || '—'
                    }}</small>
                  </label>
                }
              </details>
              @if (!slot.checking && !slot.needsMapping && !data.valid) {
                <div role="alert" class="notice danger">
                  <strong>This file needs a correction. No rows will be imported.</strong>
                  @for (issue of data.issues.slice(0, 5); track $index) {
                    <p>Row {{ issue.record }} · {{ issue.message }}</p>
                  }
                  @if (data.issues.length > 5) {
                    <p>And {{ data.issues.length - 5 }} more issues.</p>
                  }
                </div>
                @if (!slot.recorded) {
                  <details>
                    <summary>Keep a copy of this rejected file</summary>
                    <p>
                      This adds the file to History and keeps the issue visible in Review, even after a
                      corrected import.
                    </p>
                    <button class="button" [disabled]="saving()" (click)="save([slot], true)">
                      Record rejected batch
                    </button>
                  </details>
                }
              }
            }
            @if (slot.error) {
              <p class="notice danger" role="alert">{{ slot.error }}</p>
              @if (!slot.preview && slot.file) {
                <button class="button" (click)="check(slot)">Check again</button>
              }
            }
            @if (slot.saved) {
              <p class="notice success" role="status">{{ slot.saved }}</p>
            }
          </section>
        }
      </div>
      @if (saving()) {
        <p role="status">Importing records…</p>
      } @else if (selected()) {
        <div class="finance-actions">
          <button
            class="button primary"
            [disabled]="!ready().length || checking()"
            (click)="save(ready())"
          >
            {{
              ready().length === 2
                ? 'Import both files'
                : ready().length
                  ? 'Import ' + ready()[0].kind + 's'
                  : 'Import records'
            }}
          </button>
          @if (!source.trim()) {
            <span>Enter a source for these records.</span>
          }
          @if (ready().length === 1 && slots.every(hasFile) && !checking()) {
            <span>Only the ready file will be imported.</span>
          }
        </div>
      }
      @if (finished()) {
        <app-guidance [importing]="true" />
      }
    }
  `,
})
export class FinanceImport {
  readonly slots = [new FileSlot('invoice'), new FileSlot('payment')];
  private readonly api = inject(FinanceApi);
  private readonly id = workspaceId();
  private readonly cache = inject(AllocationContext).mappings;
  private readonly change = inject(ChangeDetectorRef);
  readonly saving = signal(false);
  readonly finished = signal(false);
  readonly loaded = signal(false);
  readonly sourceError = signal('');
  sources: string[] = [];
  source = '';
  sourceChoiceRequired = false;
  constructor() {
    void this.loadSources();
  }
  async loadSources() {
    this.sourceError.set('');
    try {
      this.sources = await this.api.sources(this.id);
      const prior = preference('source.' + this.id);
      this.source = this.sources.includes(prior)
        ? prior
        : this.sources.length === 1
          ? this.sources[0]
          : this.sources.length
            ? ''
            : 'books';
      this.sourceChoiceRequired = !this.source;
      this.loaded.set(true);
    } catch (error) {
      this.sourceError.set(messageFor(error));
    }
  }
  hasFile = (s: FileSlot) => !!s.file;
  selected() {
    return this.slots.some(this.hasFile);
  }
  ready() {
    return this.slots.filter((s) => s.ready);
  }
  checking() {
    return this.slots.some((s) => s.checking);
  }

  drop(slot: FileSlot, event: DragEvent) {
    event.preventDefault();
    this.choose(slot, event.dataTransfer?.files ?? null);
  }
  choose(slot: FileSlot, files: FileList | null) {
    if (this.saving()) return;
    slot.version++;
    slot.recorded = false;
    slot.file = files?.length === 1 ? files[0] : undefined;
    slot.preview = undefined;
    slot.mapping = {};
    slot.saved = '';
    slot.error = '';
    slot.expanded = false;
    slot.checking = false;
    slot.request.clear();
    this.finished.set(false);
    if (files && files.length > 1) slot.error = 'Choose one file at a time for this side.';
    if (slot.file) void this.check(slot, true);
  }
  changeSource(value: string) {
    this.source = value;
    for (const s of this.slots) {
      s.version++;
      s.recorded = false;
      s.preview = undefined;
      s.mapping = {};
      s.checking = false;
      s.error = '';
    }
  }
  recheck() {
    for (const s of this.slots) if (s.file && !s.preview && !s.checking) void this.check(s, true);
  }
  map(slot: FileSlot, key: string, value: string) {
    slot.expanded = true;
    slot.recorded = false;
    slot.mapping = { ...slot.mapping, [key]: value };
    void this.check(slot);
  }
  private identity(slot: FileSlot, data: ImportPreview) {
    return JSON.stringify([this.id, this.source, slot.kind, data.headers]);
  }
  async check(slot: FileSlot, recognize = false) {
    const file = slot.file;
    if (!file || !this.source.trim()) return;
    const version = ++slot.version;
    slot.checking = true;
    slot.error = '';
    try {
      let data = await this.api.previewImport(this.id, file, slot.kind, this.source, slot.mapping);
      if (slot.version !== version) return;
      if (recognize) {
        const remembered = this.cache.get(this.identity(slot, data));
        slot.mapping = remembered ?? data.mapping;
        if (remembered) {
          slot.expanded = true;
          data = await this.api.previewImport(this.id, file, slot.kind, this.source, slot.mapping);
        }
      }
      if (slot.version !== version) return;
      slot.preview = data;
      if (slot.needsMapping || data.headers.some((h) => !Object.values(slot.mapping).includes(h)))
        slot.expanded = true;
    } catch (e) {
      if (slot.version === version) {
        slot.preview = undefined;
        slot.error = messageFor(e);
      }
    } finally {
      if (slot.version === version) {
        slot.checking = false;
        this.change.markForCheck();
      }
    }
  }

  async save(files: FileSlot[], reject = false) {
    if (this.saving()) return;
    this.finished.set(false);
    this.saving.set(true);
    try {
      for (const slot of files) {
        if (!slot.file || slot.checking || !slot.preview || slot.preview.valid === reject) continue;
        slot.error = '';
        try {
          const batch = await this.api.import(
            this.id,
            slot.request.for([this.source, slot.mapping]),
            slot.file,
            slot.kind,
            this.source,
            slot.mapping,
          );
          const result = batch.result;
          slot.request.clear();
          if (result.valid) {
            preference('source.' + this.id, batch.sourceNamespace);
            if (!this.sources.includes(batch.sourceNamespace)) this.sources.push(batch.sourceNamespace);
            this.cache.set(this.identity(slot, result), { ...slot.mapping });
            slot.saved =
              result.accepted +
              ' ' +
              (result.accepted === 1 ? 'record' : 'records') +
              ' imported. ' +
              result.duplicates +
              (result.duplicates === 1 ? ' duplicate skipped.' : ' duplicates skipped.');
            slot.file = undefined;
            slot.preview = undefined;
          } else {
            slot.recorded = true;
            slot.preview = result;
            slot.saved = '';
            slot.error =
              'Rejected batch recorded. No records were imported. Check the original in History.';
          }
        } catch (e) {
          // The acknowledgement may have been lost. An unchanged retry uses the same key.
          slot.error = messageFor(e) + ' Check History or retry this same file.';
        }
      }
    } finally {
      this.saving.set(false);
      this.finished.set(!this.selected());
    }
  }
}
