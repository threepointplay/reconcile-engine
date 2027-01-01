import { Component, inject } from '@angular/core';
import { Router, RouterLink, RouterOutlet } from '@angular/router';
import { Desktop } from './desktop';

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
        @if (desktop.available) {
          <button class="link" (click)="desktop.load(); settings.showModal()">Settings</button>
        }
        <button class="link" (click)="help.showModal()">Help</button>
      </div>
    </header>
    <dialog #settings aria-label="Settings" class="panel">
      <div class="section-heading">
        <h2>Settings</h2>
        <button class="button compact" (click)="settings.close()">Close</button>
      </div>
      <h3>Ask Clerklet</h3>
      <p>Get a second pair of eyes on tricky matches. You decide when to ask and what to approve.</p>
      <button class="button" (click)="desktop.setup()">Set up Ask Clerklet</button>
      <p class="hint">
        Enable, change or turn off AI in the Clerklet window. You can also back up or restore all your
        work there.
      </p>
      <h3>Help Clerklet grow</h3>
      @if (desktop.configured) {
        <p>
          PostHog receives a random installation ID, version, UTC day and delivery details to count
          active installations. Financial records stay out of this signal.
        </p>
        <p class="hint">
          PostHog sees your IP during delivery. We request no location or profiles and set a one-year
          event retention period. Deletion and backups may take longer. Turning sharing off removes your
          local ID. Earlier events remain until expiry.
        </p>
        @if (desktop.sharing(); as state) {
          <button
            class="button"
            role="switch"
            [attr.aria-checked]="state.enabled"
            [disabled]="desktop.saving()"
            (click)="desktop.choose(!state.enabled)"
          >
            Usage sharing {{ state.enabled ? 'on' : 'off' }}
          </button>
        }
      } @else {
        <p>Usage sharing is off and unavailable in this build.</p>
      }
      <p role="status">{{ desktop.notice() }}</p>
    </dialog>
    @if (desktop.sharing()?.invite) {
      <aside class="panel" aria-label="Help Clerklet grow">
        <h2>Help Clerklet grow</h2>
        <p>
          Share a daily signal with PostHog to count active installations? It includes a random ID,
          version, UTC day and delivery details. No financial records. Change your choice anytime in
          Settings.
        </p>
        <div class="finance-actions">
          <button class="button" [disabled]="desktop.saving()" (click)="desktop.choose(true)">
            Allow usage sharing
          </button>
          <button class="button" [disabled]="desktop.saving()" (click)="desktop.choose(false)">
            No thanks
          </button>
          <button class="link" (click)="settings.showModal()">Privacy details</button>
        </div>
        <p role="status">{{ desktop.notice() }}</p>
      </aside>
    }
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
        Reports are for spreadsheets. Keep a separate backup before upgrades.
        @if (desktop.available) {
          Choose Back up your work in the Clerklet window. You can also restore a trusted backup there.
        } @else {
          Ask whoever manages your local installation for help with backups.
        }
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
  readonly desktop = inject(Desktop);
  private readonly router = inject(Router);
  legacy() {
    return /^\/(legacy|runs|import)\b/.test(this.router.url);
  }
}
