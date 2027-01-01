import { HttpClient } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';

interface Sharing {
  enabled: boolean;
  invite: boolean;
}

@Injectable({ providedIn: 'root' })
export class Desktop {
  private readonly http = inject(HttpClient);
  readonly available = !!document.querySelector('meta[name="clerklet-desktop"]');
  readonly configured = this.available && !!document.querySelector('meta[name="clerklet-sharing"]');
  readonly notice = signal('');
  readonly sharing = signal<Sharing | null>(null);
  readonly saving = signal(false);
  private checkedDay = '';

  setup() {
    this.notice.set('');
    this.http.post('/api/desktop/settings', {}).subscribe({
      next: () => this.notice.set('Check the Clerklet window to set up Ask Clerklet.'),
      error: () => this.notice.set('Open Settings in the Clerklet window to set up Ask Clerklet.'),
    });
  }

  load() {
    this.notice.set('');
    if (!this.configured) return;
    this.http.get<Sharing>('/api/desktop/sharing').subscribe({
      next: (value) => this.sharing.set(value),
      error: () => this.notice.set('Couldn’t read usage sharing. Try reopening Settings.'),
    });
  }

  choose(enabled: boolean) {
    if (this.saving() || !this.configured) return;
    this.saving.set(true);
    this.http.post<Sharing>('/api/desktop/sharing', { enabled }).subscribe({
      next: (value) => {
        this.saving.set(false);
        this.sharing.set(value);
        this.notice.set(value.enabled ? 'Usage sharing is on.' : 'Usage sharing is off.');
        this.checkedDay = '';
      },
      error: () => {
        this.saving.set(false);
        this.notice.set('Couldn’t save your choice. Please try again.');
      },
    });
  }

  activity(event: MouseEvent, id: string, revision: number) {
    if (
      !this.configured ||
      !event.isTrusted ||
      navigator.webdriver ||
      revision < 1 ||
      id === '1683c444-f29a-4610-9387-f245b82fee04'
    )
      return;
    const day = new Date().toISOString().slice(0, 10);
    if (this.checkedDay === day || this.saving()) return;
    this.checkedDay = day;
    this.http.post<Sharing>('/api/desktop/activity', {}).subscribe({
      next: (value) => {
        if (value.invite && !this.saving()) this.sharing.set(value);
      },
      error: () => {
        /* Best effort. Never block navigation. */
      },
    });
  }
}
