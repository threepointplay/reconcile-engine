import { firstValueFrom, Subject } from 'rxjs';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';

type Terminal = 'quit' | 'replaced' | 'disconnected';
export type Mode = 'off' | 'mock' | 'live';
export interface Preferences {
  mode: Mode;
  endpoint: string;
  model: string;
  hasKey: boolean;
}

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

  readonly setupRequested = new Subject<void>();
  readonly mode = signal<Mode | null>(null);
  readonly terminal = signal<Terminal | null>(null);
  readonly disconnected = signal(false);
  readonly restored = signal(false);
  private session = '';
  private instance = '';
  private channel?: BroadcastChannel;

  constructor() {
    if (!this.available) return;
    const link = /^#clerklet=([A-F0-9]{64})(&restored)?$/.exec(location.hash);
    if (link) {
      this.session = link[1];
      this.restored.set(!!link[2]);
      history.replaceState(history.state, '', location.pathname);
    }
    try {
      if (this.session) sessionStorage.setItem('clerklet-session', this.session);
      else this.session = sessionStorage.getItem('clerklet-session') ?? '';
    } catch {
      /* The current launch still works without tab storage. */
    }
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel('clerklet');
      this.channel.onmessage = ({ data }) => {
        if (data.instance !== this.instance) return;
        if (data.end === 'quit' || data.end === 'replaced') this.terminal.set(data.end);
        if (data.settings) this.mode.set(data.settings);
      };
    }
    this.checkInstance();
    window.addEventListener('focus', () => this.checkInstance());
    window.addEventListener('pageshow', (event) => {
      if (event.persisted) this.checkInstance();
    });
  }

  checkInstance() {
    if (this.terminal()) return;
    this.http.get('/api/desktop/state', { responseType: 'text' }).subscribe({
      next: (id) => {
        if (this.instance && this.instance !== id) this.terminal.set('disconnected');
        this.disconnected.set(false);
        this.instance = id;
      },
      error: () => {
        // Never infer a successful quit from a failed request.
        if (this.instance && !this.terminal()) this.disconnected.set(true);
      },
    });
  }

  finish(end: 'quit' | 'replaced') {
    this.channel?.postMessage({ instance: this.instance, end });
    this.terminal.set(end);
  }

  updated(settings: Mode) {
    this.mode.set(settings);
    this.channel?.postMessage({ instance: this.instance, settings });
  }

  async command<T>(
    action: 'settings' | 'preferences' | 'select' | 'restore' | 'backup' | 'quit',
    body: object = {},
  ) {
    const reopen =
      'Open Clerklet from the notification area or double-click Clerklet.exe to use these controls.';
    if (!this.session) throw new Error(reopen);
    try {
      const result = await firstValueFrom(
        this.http.post<T & { error?: string }>('/api/desktop/' + action, body, {
          headers: { 'X-Clerklet-Session': this.session },
        }),
      );
      if (result.error) throw new Error(result.error);
      return result;
    } catch (error) {
      if (!(error instanceof HttpErrorResponse)) throw error;
      if (error.status === 409)
        throw new Error('Clerklet is still working. Try again when it finishes.', { cause: error });
      if (!error.status) this.terminal.set('disconnected');
      throw new Error(reopen, { cause: error });
    }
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
