import { DesktopMenu } from './desktop-menu';
import { Component, inject } from '@angular/core';
import { Router, RouterLink, RouterOutlet } from '@angular/router';
import { Desktop } from './desktop';

@Component({
  selector: 'app-workspace',
  imports: [RouterLink, RouterOutlet, DesktopMenu],
  template: ` @if (desktop.terminal(); as state) {
      <main class="goodbye" role="status">
        <div class="halo" aria-hidden="true">
          @if (state === 'quit') {
            <svg width="60" height="60" viewBox="0 0 60 60" fill="none">
              <path
                d="m13 31 11 11 23-24"
                stroke="currentColor"
                stroke-width="5"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
            </svg>
          } @else {
            <img src="clerklet.svg" width="52" height="52" alt="" />
          }
        </div>
        @switch (state) {
          @case ('quit') {
            <h1>See you next time.</h1>
            <p>Clerklet is closing on your computer.</p>
            <p>You can safely close this tab.</p>
          }
          @case ('replaced') {
            <h1>Your workspaces have changed.</h1>
            <p>Close this tab and use the restored copy of Clerklet.</p>
          }
          @default {
            <h1>This tab lost its connection.</h1>
            <p>Open Clerklet again and check History before repeating any changes.</p>
          }
        }
      </main>
    } @else {
      @if (desktop.disconnected()) {
        <div role="alert" class="connection-lost">
          <h2>Clerklet isn’t connected.</h2>
          <p>
            If you quit Clerklet, you can close this tab. Otherwise, reconnect or reopen Clerklet and
            check your recent changes.
          </p>
          <button class="button" (click)="desktop.checkInstance()">Reconnect</button>
        </div>
      }
      <div [hidden]="desktop.disconnected()">
        <a class="skip-link" href="#workspace-content" (click)="$event.preventDefault(); content.focus()"
          >Skip to content</a
        >
        <header class="mast">
          <div class="rail">
            <a class="brand" routerLink="/"
              ><img src="clerklet.svg" alt="" width="35" height="35" />Clerklet</a
            >
            <a routerLink="/">Workspaces</a>
            <button class="link" (click)="help.showModal()">Help</button>
            @if (desktop.available) {
              <app-desktop-menu />
            }
          </div>
        </header>
        @if (desktop.restored()) {
          <div class="rail notice" role="status">
            Backup restored. Check your balances and history.
            <button class="link" (click)="desktop.restored.set(false)">Dismiss</button>
          </div>
        }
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
              <button class="link" (click)="desktop.setupRequested.next()">Privacy details</button>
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
            Check the payment and invoice in Review. Preview the balances before confirming. History lets
            you reverse a whole allocation group.
          </p>
          <p>
            If no invoice fits, choose Leave unapplied and record why. Check Reviewed payments to reopen
            it. The money stays available. Check your name in Reviewed by each time.
          </p>
          <p>
            Reports are for spreadsheets. Keep a separate backup before upgrades.
            @if (desktop.available) {
              Open Menu to back up all your workspaces or restore a trusted backup. Closing this tab
              leaves Clerklet running. Reopen it from the notification area or double-click Clerklet.exe.
              If the browser won’t open, choose Troubleshooting from the Clerklet icon near the clock.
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
        </main>
      </div>
    }`,
})
export class Workspace {
  readonly desktop = inject(Desktop);
  private readonly router = inject(Router);
  legacy() {
    return /^\/(legacy|runs|import)\b/.test(this.router.url);
  }
}
