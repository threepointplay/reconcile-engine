import { Component } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-workspace',
  imports: [RouterLink, RouterLinkActive, RouterOutlet],
  template: `
    <a class="skip-link" href="#workspace-content">Skip to content</a>
    <aside class="sidebar">
      <a class="brand" routerLink="/">
        <span class="brand-mark" aria-hidden="true"><span></span><span></span><span></span></span>
        <span>Reconcile Engine<small>Financial operations</small></span>
      </a>
      <nav aria-label="Workspace">
        <a
          routerLink="/"
          routerLinkActive="active"
          [routerLinkActiveOptions]="{ exact: true }"
          ariaCurrentWhenActive="page"
          >Workspaces</a
        >
        <a routerLink="/legacy" routerLinkActive="active" ariaCurrentWhenActive="page">V3 overview</a>
        <a routerLink="/runs" routerLinkActive="active" ariaCurrentWhenActive="page">Run history</a>
        <a routerLink="/import" routerLinkActive="active" ariaCurrentWhenActive="page">V3 import</a>
      </nav>
    </aside>
    <main id="workspace-content" tabindex="-1">
      <router-outlet />
    </main>
  `,
})
export class Workspace {}
