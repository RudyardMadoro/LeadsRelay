import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/authentication/session.service';
import { allowed } from '../../core/permissions/navigation';
import { MessengerComponent } from './messenger.component';
import { MessengerPage } from './messenger-api.service';

describe('Messenger Page connections', () => {
  const base = '/api/workspaces/west/integrations/messenger/';
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([{path: 'integrations/messenger', component: MessengerComponent}]),
      {provide: SessionService, useValue: {workspaceId: () => 'west', can: () => true}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('restricts Messenger setup to active administrators', () => {
    const member = {role: 'SALES_MANAGER', status: 'ACTIVE', permissions: ['MANAGE_SALES', 'VIEW_SALES_DATA'],
      workspaceId: 'west', workspaceName: 'Office', managedTeamCount: 0};
    expect(allowed(member, 'messenger')).toBeFalse();
    expect(allowed({...member, role: 'WORKSPACE_ADMIN'}, 'messenger')).toBeTrue();
    expect(allowed({...member, role: 'WORKSPACE_ADMIN', status: 'SUSPENDED'}, 'messenger')).toBeFalse();
  });

  it('uses the signed-in Page list, submits one selection and only shows verified readiness', async () => {
    const route = await RouterTestingHarness.create();
    const c = await route.navigateByUrl('/integrations/messenger?authorization=success', MessengerComponent);
    const pages = [{pageId: 'one', name: 'Main'}, {pageId: 'two', name: 'Branch'}];
    http.expectOne(base + 'pages').flush([]);
    http.expectOne(base + 'available').flush(pages);
    await route.fixture.whenStable();
    route.detectChanges();
    const screen = route.routeNativeElement!;
    expect(screen.querySelectorAll('input[type=checkbox]').length).toBe(2);
    c.environment.setValue('SANDBOX');
    c.toggle('unlisted', true);
    c.connect();
    http.expectNone(base + 'pages');
    c.toggle('unlisted', false);
    c.toggle('one', true);
    c.toggle('two', true);
    c.connect();
    c.connect();
    const connect = http.expectOne(base + 'pages');
    expect(connect.request.body).toEqual({pageIds: ['one','two'], environment: 'SANDBOX'});
    const records = pages.map(page => ({...page, id: page.pageId, verificationState: 'VERIFIED', testReady: true,
      permissions: ['pages_messaging'], webhookFields: ['messages'], enabled: true, webhookSubscribed: page.pageId === 'one'}));
    connect.flush(records);
    TestBed.tick();
    http.expectOne(base + 'pages').flush(records);
    await route.fixture.whenStable();
    route.detectChanges();
    expect(screen.querySelectorAll('article').length).toBe(2);
    expect(screen.textContent).toContain('Configuration Incomplete');
    const first = c.pages.value()![0];
    c.change(first, 'disconnect');
    http.expectNone(base + 'pages/one/disconnect');
    c.disconnecting.set(first);
    c.change(first, 'disconnect');
    http.expectOne(base + 'pages/one/disconnect').flush({...first, enabled: false, verificationState: 'DISCONNECTED'});
    TestBed.tick();
    http.expectOne(base + 'pages').flush([]);
    expect(c.notice()).toContain('Disconnected');
  });

  it('does not begin discovery after a rejected callback', async () => {
    const route = await RouterTestingHarness.create();
    const c = await route.navigateByUrl('/integrations/messenger?authorization=invalid', MessengerComponent);
    http.expectOne(base + 'pages').flush([]);
    http.expectNone(base + 'available');
    expect(c.error()).toContain('could not be verified');
    expect(c.state({enabled: true, verificationState: 'VERIFIED', webhookSubscribed: true} as MessengerPage)).toBe('CONFIGURATION_INCOMPLETE');
  });
});
