import { Component, inject } from '@angular/core';
import { Router, RouterLink, RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-workspace',
  imports: [RouterLink, RouterOutlet],
  template: ` <a
      class="skip-link"
      href="#workspace-content"
      (click)="$event.preventDefault(); content.focus()"
      >Skip to content</a
    >
    <header class="mast">
      <div class="rail">
        <a class="brand" routerLink="/"
          ><img src="clerklet.svg" alt="" width="35" height="35" />Clerklet</a
        >
        <a routerLink="/">Workspaces</a>
        <button class="link" (click)="help.showModal()">Help</button>
      </div>
    </header>
    <dialog #help aria-label="Clerklet help" class="panel">
      <div class="section-heading">
        <h2>Working with Clerklet</h2>
        <button class="button compact" (click)="help.close()">Close</button>
      </div>
      <p>
        Import original CSV totals, then match payments. Keep automatic references off to review
        everything before applying money.
      </p>
      <p>
        Check the payment and invoice in Review. Preview the balances before confirming. History lets you
        reverse a whole allocation group.
      </p>
      <p>
        If no invoice fits, choose Leave unapplied and record why. Check Reviewed payments to reopen it.
        The money stays available. Check your name in Reviewed by each time.
      </p>
      <p>
        Reports are for spreadsheets. Keep a separate database backup before upgrades. Ask whoever
        manages your local installation for help with backups.
      </p>
      <a routerLink="/runs" (click)="help.close()">Earlier runs (V3)</a>
    </dialog>
    <main #content id="workspace-content" tabindex="-1">
      @if (legacy()) {
        <nav class="rail" aria-label="Workspace">
          <strong>Earlier runs · V3</strong> <a routerLink="/legacy">V3 overview</a
          ><a routerLink="/runs">Run history</a><a routerLink="/import">V3 import</a>
        </nav>
        <p class="hint">
          Earlier runs have their own reports and decisions, separate from workspace balances.
        </p>
      }
      <router-outlet />
    </main>`,
})
export class Workspace {
  private readonly router = inject(Router);
  legacy() {
    return /^\/(legacy|runs|import)\b/.test(this.router.url);
  }
}
