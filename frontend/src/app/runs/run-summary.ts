import { AsyncPipe, DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';

import { WorkspaceApi } from '../shared/api';
import { LabelPipe } from '../shared/presentation';
import { ControlTable, ExceptionCounts } from './control-table';
import { RunContext } from './run-context';

@Component({
  selector: 'app-run-summary',
  imports: [AsyncPipe, DatePipe, RouterLink, ControlTable, ExceptionCounts, LabelPipe],
  template: `
    @if (context.detail$ | async; as data) {
      @if (data.state === 'ready') {
        @switch (data.value.run.status) {
          @case ('QUEUED') {
            <p class="notice" role="status">
              Queued for reconciliation. This page updates automatically.
            </p>
          }
          @case ('RUNNING') {
            <p class="notice" role="status">
              Reconciling inputs · attempt {{ data.value.run.attempt }}.
            </p>
          }
          @case ('FAILED') {
            <div class="notice danger" role="alert">
              <div>
                <strong>{{
                  data.value.run.errorCode === 'INVALID_INPUT'
                    ? 'CSV validation failed'
                    : 'Processing failed'
                }}</strong>
                <p>{{ data.value.run.errorMessage }}</p>
              </div>
              <a class="button compact" routerLink="/import">New import</a>
            </div>
          }
        }
        @if (context.summary$ | async; as summary) {
          @switch (summary.state) {
            @case ('loading') {
              <p class="notice" role="status">Loading financial controls…</p>
            }
            @case ('error') {
              <p class="notice danger" role="alert">
                {{ summary.message }}
                <button class="button compact" (click)="context.refresh.next()">Try again</button>
              </p>
            }
            @case ('ready') {
              <dl class="metric-grid">
                <div>
                  <dt>Engine confirmed payments</dt>
                  <dd>{{ summary.value.metrics['confirmed_payments'] }}</dd>
                </div>
                <div>
                  <dt>Engine unresolved payments</dt>
                  <dd>{{ summary.value.metrics['unresolved_payments'] }}</dd>
                </div>
                <div>
                  <dt>Review allocations</dt>
                  <dd>{{ summary.value.financialResolutions }}</dd>
                </div>
              </dl>
              <div class="overview-grid">
                <app-control-table [summary]="summary.value" [showImportControls]="true" />
                <app-exception-counts [summary]="summary.value" />
              </div>
            }
          }
        }
        <div class="detail-grid">
          <section class="panel">
            <header class="panel-header"><h2>Input provenance</h2></header>
            <dl class="inset facts">
              <div>
                <dt>Run ID</dt>
                <dd class="mono wrap">{{ data.value.run.id }}</dd>
              </div>
              <div>
                <dt>Job ID</dt>
                <dd class="mono wrap">{{ data.value.run.jobId }}</dd>
              </div>
              <div>
                <dt>Candidate window</dt>
                <dd>{{ data.value.run.reviewWindowDays }} days</dd>
              </div>
              <div>
                <dt>AI review</dt>
                <dd>{{ data.value.run.aiEnabled ? 'Requested' : 'Disabled' }}</dd>
              </div>
              @if (data.value.run.finishedAt; as finished) {
                <div>
                  <dt>Finished</dt>
                  <dd>{{ finished | date: 'MMM d, yyyy · HH:mm:ss' }}</dd>
                </div>
              }
              @for (input of data.value.inputs; track input.kind) {
                <div>
                  <dt>{{ input.kind | label }} dataset</dt>
                  <dd>
                    <a [href]="api.input(data.value.run.id, input.kind)" download>{{
                      input.filename
                    }}</a>
                    <span class="hint"> · {{ input.bytes }} bytes</span>
                    <code class="fingerprint">SHA-256 {{ input.sha256 }}</code>
                  </dd>
                </div>
              }
            </dl>
          </section>
          <section class="panel">
            <header class="panel-header">
              <div>
                <h2>Original engine reports</h2>
                <p>Exports reflect the result at processing time.</p>
              </div>
            </header>
            @if (data.value.resultSha256; as digest) {
              <div class="inset hint">
                Snapshot schema v{{ data.value.resultVersion }}
                <code class="fingerprint">SHA-256 {{ digest }}</code>
              </div>
            }
            <ul class="artifact-list">
              @for (artifact of data.value.artifacts; track artifact.filename) {
                <li>
                  <a [href]="api.artifact(data.value.run.id, artifact.filename)" download>{{
                    artifact.filename
                  }}</a>
                  <span>{{ artifact.bytes }} bytes</span>
                  <code class="fingerprint">SHA-256 {{ artifact.sha256 }}</code>
                </li>
              } @empty {
                <li>No reports available.</li>
              }
            </ul>
          </section>
        </div>
      }
    }
  `,
})
export class RunSummary {
  readonly context = inject(RunContext);
  readonly api = inject(WorkspaceApi);
}
