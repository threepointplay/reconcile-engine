import { Component, input } from '@angular/core';
import { KeyValuePipe } from '@angular/common';

import { Summary } from '../shared/api';
import { LabelPipe, MinorPipe } from '../shared/presentation';

@Component({
  selector: 'app-control-table',
  imports: [LabelPipe, MinorPipe],
  template: `
    <section class="panel" aria-labelledby="control-heading">
      <header class="panel-header">
        <div>
          <h2 id="control-heading">Financial controls</h2>
          <p>Current payment balances by currency, including committed settlements.</p>
        </div>
      </header>
      <div class="table-scroll">
        <table class="numeric">
          <thead>
            <tr>
              <th scope="col">Currency</th>
              <th scope="col">Accepted</th>
              <th scope="col">Engine confirmed</th>
              <th scope="col">Review allocations</th>
              <th scope="col">Confirmed</th>
              <th scope="col">Unresolved</th>
            </tr>
          </thead>
          <tbody>
            @for (row of summary().controls; track row.kind + row.currency) {
              @if (row.kind === 'payment') {
                <tr>
                  <th scope="row">{{ row.currency || 'Unspecified' }}</th>
                  <td>{{ row.acceptedMinor | minor }}</td>
                  <td>{{ row.originalConfirmedMinor | minor }}</td>
                  <td>{{ row.resolutionMinor | minor }}</td>
                  <td class="confirmed">{{ row.confirmedMinor | minor }}</td>
                  <td class="unresolved">{{ row.unresolvedMinor | minor }}</td>
                </tr>
              }
            }
            @if (!hasPayments()) {
              <tr>
                <td colspan="6" class="empty">No payment records in this run.</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
      @if (showImportControls()) {
        <details class="inset">
          <summary>Imported and quarantined balances</summary>
          <div class="table-scroll">
            <table class="numeric">
              <thead>
                <tr>
                  <th scope="col">Source</th>
                  <th scope="col">Currency</th>
                  <th scope="col">Records</th>
                  <th scope="col">Raw amount</th>
                  <th scope="col">Accepted</th>
                  <th scope="col">Invalid</th>
                  <th scope="col">Duplicate</th>
                  <th scope="col">Unquantified rows</th>
                </tr>
              </thead>
              <tbody>
                @for (row of summary().controls; track row.kind + row.currency) {
                  <tr>
                    <th scope="row">{{ row.kind | label }}</th>
                    <td>{{ row.currency || 'Unspecified' }}</td>
                    <td>{{ row.rawRecords }}</td>
                    <td>{{ row.rawMinor | minor }}</td>
                    <td>{{ row.acceptedMinor | minor }}</td>
                    <td>{{ row.invalidMinor | minor }}</td>
                    <td>{{ row.duplicateMinor | minor }}</td>
                    <td>{{ row.rawUnquantifiedRecords }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </details>
      }
    </section>
  `,
})
export class ControlTable {
  readonly summary = input.required<Summary>();
  readonly showImportControls = input(false);

  hasPayments(): boolean {
    return this.summary().controls.some((row) => row.kind === 'payment');
  }
}

@Component({
  selector: 'app-exception-counts',
  imports: [KeyValuePipe, LabelPipe],
  template: `
    <section class="panel" aria-labelledby="breakdown-heading">
      <header class="panel-header"><h2 id="breakdown-heading">Exception categories</h2></header>
      <dl class="count-list">
        @for (category of summary().exceptionCategories | keyvalue: null; track category.key) {
          <div>
            <dt>{{ category.key | label }}</dt>
            <dd>{{ category.value }}</dd>
          </div>
        } @empty {
          <div><dt>No exceptions in this run.</dt></div>
        }
      </dl>
    </section>
  `,
})
export class ExceptionCounts {
  readonly summary = input.required<Summary>();
}
