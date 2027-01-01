import { DatePipe } from '@angular/common';
import { Component, ElementRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActionList } from './action-list';
import { Desktop, Mode, Preferences } from './desktop';

type Screen =
  | 'Settings'
  | 'Ask Clerklet'
  | 'Back up your work'
  | 'Restore from a backup'
  | 'Quit Clerklet'
  | 'About Clerklet';
interface Selection {
  selection: string;
  file: string;
  created?: string;
}

@Component({
  selector: 'app-desktop-menu',
  imports: [ActionList, FormsModule, DatePipe],
  templateUrl: './desktop-menu.html',
  styleUrl: './desktop-menu.css',
})
export class DesktopMenu {
  readonly desktop = inject(Desktop);
  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  readonly screen = signal<Screen>('Settings');
  readonly progress = signal('');
  readonly error = signal('');
  readonly message = signal('');
  readonly selected = signal<Selection | null>(null);
  readonly preferences = signal<Preferences | null>(null);
  readonly actions: { label: Screen; icon: string; divider?: boolean }[] = [
    {
      label: 'Settings',
      icon: 'M4 7h4m4 0h8M4 17h8m4 0h4M12 7a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm4 10a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z',
    },
    { label: 'Back up your work', icon: 'M3 4h18v5H3zM5 9v11h14V9m-9 4h4' },
    { label: 'Restore from a backup', icon: 'M4 10a8 8 0 1 1 1 7M4 5v5h5m3-2v5l3 2' },
    {
      label: 'About Clerklet',
      icon: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM12 11v5m0-9v.5',
      divider: true,
    },
    { label: 'Quit Clerklet', icon: 'M12 3v9M7 6a8 8 0 1 0 10 0', divider: true },
  ];
  mode: Mode = 'off';
  provider = 'groq';
  endpoint = '';
  model = '';
  key = '';
  authorized = false;
  private readonly groq = 'https://api.groq.com/openai/v1/chat/completions';

  constructor() {
    this.desktop.setupRequested.pipe(takeUntilDestroyed()).subscribe(() => this.open('Ask Clerklet'));
  }

  open(screen: Screen) {
    this.screen.set(screen);
    this.selected.set(null);
    this.error.set('');
    this.message.set('');
    this.key = '';
    this.authorized = false;
    const dialog = this.dialog().nativeElement;
    if (!dialog.open) dialog.showModal();
    dialog.focus();
    dialog.scrollTop = 0;
    if (screen === 'Settings' || screen === 'Ask Clerklet') {
      this.desktop.load();
      this.preferences.set(null);
      void this.run('Reading your settings…', async () => {
        const info = await this.desktop.command<Preferences>('settings');
        this.preferences.set(info);
        this.desktop.mode.set(info.mode);
        this.mode = info.mode;
        this.provider = !info.endpoint || info.endpoint === this.groq ? 'groq' : 'custom';
        this.endpoint = info.endpoint;
        this.model = info.model || 'openai/gpt-oss-120b';
      });
    }
  }

  private async run(status: string, action: () => Promise<void>) {
    if (this.progress()) return;
    this.progress.set(status);
    this.error.set('');
    this.message.set('');
    try {
      await action();
    } catch (error) {
      this.error.set(error instanceof Error ? error.message : 'Please try again.');
    } finally {
      this.progress.set('');
    }
  }

  save() {
    if (this.mode === 'live' && !this.authorized) return;
    return this.run('Saving settings…', async () => {
      const result = await this.desktop.command<Preferences>('preferences', {
        mode: this.mode,
        endpoint: this.provider === 'groq' ? this.groq : this.endpoint.trim(),
        model: this.model.trim(),
        apiKey: this.key.trim(),
      });
      this.key = '';
      this.preferences.set(result);
      this.desktop.updated(result.mode);
      this.screen.set('Settings');
      this.message.set('Ask Clerklet settings saved.');
    });
  }

  backup() {
    return this.run('Backing up your work…', async () => {
      const result = await this.desktop.command<{ saved?: boolean }>('backup');
      if (result.saved) this.message.set('Your backup is ready. Keep it somewhere private.');
    });
  }

  pick() {
    this.selected.set(null);
    return this.run('Choose a backup in the Windows file window…', async () => {
      const result = await this.desktop.command<Selection>('select');
      if (result.selection) this.selected.set(result);
    });
  }

  restore(selection: string) {
    return this.run('Checking and restoring all workspaces…', async () => {
      const result = await this.desktop.command<{ link: string }>('restore', { selection });
      if (!/^http:\/\/127\.0\.0\.1:\d+\/\?handoff=[a-f0-9]{32}#clerklet=[A-F0-9]{64}$/.test(result.link))
        throw new Error('Reopen Clerklet to check your restored work.');
      this.desktop.finish('replaced');
      location.replace(result.link + '&restored');
    });
  }

  quit() {
    return this.run('Tidying things up…', async () => {
      const result = await this.desktop.command<{ closing: boolean }>('quit');
      if (result.closing) this.desktop.finish('quit');
    });
  }
}
