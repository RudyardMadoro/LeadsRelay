import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { SessionService } from '../../core/authentication/session.service';
import { Reminder, RemindersService } from './reminders.service';

describe('Workspace reminders', () => {
  const workspace = signal('west');
  const allowed = signal(true);
  const reminder: Reminder = {
    id: 'reminder', leadId: 'lead', taskId: 'task', title: 'Call',
    trigger: 'ASSIGNED', readAt: null, createdAt: '2026-12-13T12:00:00Z'
  };
  let http: HttpTestingController;
  beforeEach(() => {
    workspace.set('west');
    allowed.set(true);
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), RemindersService,
      {provide: SessionService, useValue: {workspaceId: workspace, can: allowed, membership: () => undefined}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('clears previous data immediately, cancels outstanding reads and respects lost permissions', () => {
    const store = TestBed.inject(RemindersService);
    TestBed.tick();
    http.expectOne('/api/workspaces/west/reminders').flush([reminder]);
    expect(store.unread()).toBe(1);
    store.refresh();
    TestBed.tick();
    const pending = http.expectOne('/api/workspaces/west/reminders');
    workspace.set('east');
    allowed.set(false);
    expect(store.items()).toEqual([]);
    TestBed.tick();
    expect(pending.cancelled).toBeTrue();
    http.expectNone('/api/workspaces/east/reminders');
  });

  it('reuses the initial request and revalidates on later visits to the list', () => {
    const now = spyOn(Date, 'now').and.returnValue(10000);
    const store = TestBed.inject(RemindersService);
    TestBed.tick();
    store.onListOpened();
    TestBed.tick();
    http.expectOne('/api/workspaces/west/reminders').flush([reminder]);
    store.onListOpened();
    TestBed.tick();
    http.expectNone('/api/workspaces/west/reminders');
    now.and.returnValue(20000);
    store.onListOpened();
    TestBed.tick();
    http.expectOne('/api/workspaces/west/reminders').flush([]);
    expect(store.unread()).toBe(0);
  });

  it('marks a reminder read only after the server reconfirms access', () => {
    const store = TestBed.inject(RemindersService);
    TestBed.tick();
    http.expectOne('/api/workspaces/west/reminders').flush([reminder]);
    store.read(reminder).subscribe();
    expect(store.unread()).toBe(1);
    http.expectOne({method: 'POST', url: '/api/workspaces/west/reminders/reminder/read'}).flush({leadId: 'lead'});
    expect(store.unread()).toBe(0);
  });
});
