import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Desktop } from './desktop';

describe('Desktop privacy', () => {
  let http: HttpTestingController;
  const click = { isTrusted: true } as MouseEvent;
  const activity = '/api/desktop/activity';

  function mark(name: string) {
    const meta = document.createElement('meta');
    meta.name = 'clerklet-' + name;
    document.head.append(meta);
  }

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    document.querySelectorAll('meta[name^="clerklet-"]').forEach((node) => node.remove());
    vi.unstubAllGlobals();
  });

  it('does nothing during development or without release configuration', () => {
    const desktop = TestBed.inject(Desktop);
    desktop.load();
    desktop.activity(click, 'real', 4);
    expect(desktop.configured).toBe(false);
    http.expectNone(activity);
  });

  it('keeps a disconnected tab distinct from an acknowledged quit', () => {
    mark('desktop');
    const desktop = TestBed.inject(Desktop);
    http.expectOne('/api/desktop/state').flush('instance');
    desktop.checkInstance();
    http.expectOne('/api/desktop/state').error(new ProgressEvent('error'));
    expect(desktop.disconnected()).toBe(true);
    expect(desktop.terminal()).toBeNull();
    desktop.checkInstance();
    http.expectOne('/api/desktop/state').flush('instance');
    expect(desktop.disconnected()).toBe(false);
    desktop.checkInstance();
    http.expectOne('/api/desktop/state').flush('replacement');
    expect(desktop.terminal()).toBe('disconnected');
  });

  it('excludes automation, empty and sample workspaces before the local signal', () => {
    mark('desktop');
    mark('sharing');
    const desktop = TestBed.inject(Desktop);
    http.expectOne('/api/desktop/state').flush('instance');
    vi.stubGlobal('navigator', { webdriver: true });
    desktop.activity(click, 'real', 4);
    vi.stubGlobal('navigator', { webdriver: false });
    desktop.activity(click, '1683c444-f29a-4610-9387-f245b82fee04', 4);
    desktop.activity(click, 'real', 0);
    desktop.activity(new MouseEvent('click'), 'real', 4);
    http.expectNone(activity);
    desktop.activity(click, 'real', 4);
    const local = http.expectOne(activity);
    expect(local.request.body).toEqual({});
    local.flush({ invite: true, enabled: false });
    expect(desktop.sharing()?.invite).toBe(true);
    desktop.choose(false);
    const decline = http.expectOne('/api/desktop/sharing');
    expect(decline.request.body).toEqual({ enabled: false });
    decline.flush({ invite: false, enabled: false });
    expect(desktop.sharing()?.invite).toBe(false);
  });
});
