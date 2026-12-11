import { DatePipe } from '@angular/common';
import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';

import { Run } from '../shared/api';
import { Status } from '../shared/presentation';

@Component({
  selector: 'app-run-list',
  imports: [DatePipe, RouterLink, Status],
  template: `
    <div class="table-scroll">
      <table>
        <caption class="sr-only">
          Reconciliation runs
        </caption>
        <thead>
          <tr>
            <th scope="col">Run</th>
            <th scope="col">Imported</th>
            <th scope="col">Status</th>
            <th scope="col">Completed</th>
            <th scope="col">Review mode</th>
          </tr>
        </thead>
        <tbody>
          @for (run of runs(); track run.id) {
            <tr>
              <td>
                <a class="record-link mono" [routerLink]="['/runs', run.id]">{{ run.id.slice(0, 8) }}</a>
              </td>
              <td>{{ run.createdAt | date: 'MMM d, yyyy · HH:mm' }}</td>
              <td><app-status [value]="run.status" /></td>
              <td>{{ run.finishedAt ? (run.finishedAt | date: 'MMM d · HH:mm') : '—' }}</td>
              <td>{{ run.aiEnabled ? 'AI requested' : 'Deterministic' }}</td>
            </tr>
          } @empty {
            <tr>
              <td colspan="5" class="empty">No runs found.</td>
            </tr>
          }
        </tbody>
      </table>
    </div>
  `,
})
export class RunList {
  readonly runs = input.required<Run[]>();
}
