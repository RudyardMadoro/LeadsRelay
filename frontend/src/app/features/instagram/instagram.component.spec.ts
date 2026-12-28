import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/authentication/session.service';
import { allowed } from '../../core/permissions/navigation';
import { Failure, Health } from '../whatsapp/integration-api.service';
import { canReplay } from '../whatsapp/webhooks.component';
import { InstagramComponent } from './instagram.component';

describe('Instagram administration', () => {
  const base = '/api/workspaces/west/integrations/instagram/';
  const list = base + 'accounts';
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([{path: 'integrations/instagram', component: InstagramComponent}]),
      {provide: SessionService, useValue: {workspaceId: () => 'west', can: () => true}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('limits connections and recoverable replay to active administrators', () => {
    const member = {role: 'WORKSPACE_ADMIN', status: 'ACTIVE', permissions: ['MANAGE_SALES'],
      workspaceId: 'west', workspaceName: 'West', managedTeamCount: 0};
    expect(allowed(member, 'instagram')).toBeTrue();
    expect(allowed({...member, status: 'SUSPENDED'}, 'instagram')).toBeFalse();
    expect(allowed({...member, role: 'SALES_MANAGER'}, 'instagram')).toBeFalse();
    const item = {state: 'QUARANTINED', provider: 'INSTAGRAM', replayable: true} as Failure;
    const account = {channel: 'INSTAGRAM', enabled: true, webhookSubscribed: true, verifiedAt: '2026-01-01'} as Health;
    expect(canReplay(item, [account], false)).toBeFalse();
    expect(canReplay({...item, replayable: false}, [account], true)).toBeFalse();
    expect(canReplay(item, [account], true)).toBeTrue();
  });

  it('rejects unverified callbacks and invalid redirect URLs', async () => {
    const route = await RouterTestingHarness.create();
    const c = await route.navigateByUrl('/integrations/instagram?authorization=invalid', InstagramComponent);
    http.expectOne(list).flush([]);
    http.expectNone(base + 'available');
    expect(c.error()).toContain('could not be verified');
    c.authorize();
    http.expectOne(base + 'authorize').flush({url: 'https://www.facebook.com.example.org/dialog/oauth?state=bad'});
    expect(c.error()).toContain('Invalid Facebook');
  });

  it('selects only discovered accounts, tests access and requires confirmation before disconnect', async () => {
    const route = await RouterTestingHarness.create();
    const c = await route.navigateByUrl('/integrations/instagram?authorization=success', InstagramComponent);
    const profiles = [{name: 'Sales', username: 'sales', accountId: 'one', pageName: 'Sales Page', pageId: 'p1'},
      {name: 'Support', username: null, accountId: 'two', pageName: 'Support Page', pageId: 'p2'}];
    http.expectOne(list).flush([]);
    http.expectOne(base + 'available').flush(profiles);
    await route.fixture.whenStable();
    route.detectChanges();
    const screen = route.routeNativeElement!;
    expect(screen.textContent).toContain('Sales Page');
    expect(screen.textContent).not.toContain('@null');
    c.environment.setValue('SANDBOX');
    c.toggle('outside', true);
    c.connect();
    http.expectNone(list);
    c.toggle('outside', false);
    c.toggle('one', true);
    c.toggle('two', true);
    c.connect();
    c.connect();
    const request = http.expectOne(list);
    expect(request.request.body).toEqual({environment: 'SANDBOX', accountIds: ['one','two']});
    const records = profiles.map(p => ({...p, id: p.accountId, enabled: true, verificationState: 'VERIFIED', testReady: true,
      webhookSubscribed: true, webhookFields: [], permissions: ['instagram_manage_messages'], unsupportedCount: 4}));
    request.flush(records);
    TestBed.tick();
    http.expectOne(list).flush(records);
    await route.fixture.whenStable();
    route.detectChanges();
    expect(screen.querySelectorAll('article').length).toBe(2);
    expect(screen.textContent).toContain('Connected');
    expect(screen.textContent).toContain('instagram_manage_messages');
    expect(screen.querySelector('a')?.getAttribute('href')).toContain('channel=INSTAGRAM&connectionId=one');
    const account = c.accounts.value()![0];
    c.change(account, 'verify');
    const expired = {...account, verificationState: 'TOKEN_EXPIRED', latestError: 'Reconnect this account.'};
    http.expectOne(list + '/one/verify').flush(expired);
    TestBed.tick();
    http.expectOne(list).flush([expired]);
    await route.fixture.whenStable();
    route.detectChanges();
    expect(screen.textContent).toContain('Reconnect this account.');
    c.change(account, 'disconnect');
    http.expectNone(list + '/one/disconnect');
    c.disconnecting.set(account);
    c.change(account, 'disconnect');
    http.expectOne(list + '/one/disconnect').flush({...expired, verificationState: 'DISCONNECTED', enabled: false});
    TestBed.tick();
    http.expectOne(list).flush([]);
    expect(c.notice()).toContain('Disconnected');
  });
});
