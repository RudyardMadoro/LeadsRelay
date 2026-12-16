import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { fakeAsync, flushMicrotasks, TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { navigation } from '../../core/permissions/navigation';
import { AuthComponent } from '../authentication/auth.component';
import { InvitationsComponent } from './invitations.component';
import { ServicesComponent } from './services.component';
import { TeamsComponent } from './teams.component';

describe('Workspace form submissions', () => {
  const base = '/api/workspaces/west/';
  const identity = {
    user: {email: 'operator@example.test'}, activeWorkspaceId: 'west',
    memberships: [{
      workspaceId: 'west', workspaceName: 'West', role: 'WORKSPACE_ADMIN', status: 'ACTIVE',
      permissions: ['MANAGE_SALES', 'MANAGE_TEAMS', 'MANAGE_INVITATIONS', 'VIEW_SALES_DATA']
    }]
  };
  let http: HttpTestingController;

  beforeEach(async () => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([]),
      {provide: ActivatedRoute, useValue: {snapshot: {routeConfig: {path: 'workspaces'}}}}
    ]});
    http = TestBed.inject(HttpTestingController);
    const ready = TestBed.inject(SessionService).restore();
    http.expectOne('/api/auth/me').flush(identity);
    await ready;
  });

  afterEach(() => http.verify());

  function submit(root: HTMLElement, value: string) {
    const form = root.querySelector('form')!;
    const input = form.querySelector('input')!;
    input.value = value;
    input.dispatchEvent(new Event('input', {bubbles: true}));
    const event = new SubmitEvent('submit', {bubbles: true, cancelable: true});
    form.dispatchEvent(event);
    expect(event.defaultPrevented).withContext('The browser must stay on the current page').toBeTrue();
    return input;
  }

  it('creates a team from the dialog and refreshes the list', async () => {
    const fixture = TestBed.createComponent(TeamsComponent);
    fixture.detectChanges();
    http.expectOne(base + 'teams').flush([]);
    await fixture.whenStable();
    fixture.nativeElement.querySelector('.page-heading button').click();
    fixture.detectChanges();
    submit(fixture.nativeElement, '  North  ');
    const request = http.expectOne({method: 'POST', url: base + 'teams'});
    expect(request.request.body).toEqual({name: 'North'});
    request.flush(null);
    fixture.detectChanges();
    http.expectOne(base + 'teams').flush([{id: 'north', name: 'North'}]);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('dialog')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('North');
  });

  it('adds a service through the workspace API and clears the input', async () => {
    const fixture = TestBed.createComponent(ServicesComponent);
    fixture.detectChanges();
    const list = base + 'services?includeInactive=true';
    http.expectOne(list).flush([]);
    await fixture.whenStable();
    const input = submit(fixture.nativeElement, '  Installation  ');
    const request = http.expectOne({method: 'POST', url: base + 'services'});
    expect(request.request.body).toEqual({name: 'Installation'});
    request.flush(null);
    expect(input.value).toBe('');
    fixture.detectChanges();
    http.expectOne(list).flush([{id: 'install', name: 'Installation', active: true}]);
    await fixture.whenStable();
  });

  it('allows service creation without requesting records a manager cannot read', async () => {
    const session = TestBed.inject(SessionService);
    const ready = session.restore();
    http.expectOne('/api/auth/me').flush({...identity, memberships: [{...identity.memberships[0], permissions: ['MANAGE_SALES']}]});
    await ready;
    const items = navigation(session.membership()).flatMap(group => group.items.map(page => page.path));
    expect(items).toContain('services');
    expect(items).not.toContain('leads');
    const fixture = TestBed.createComponent(ServicesComponent);
    fixture.detectChanges();
    submit(fixture.nativeElement, 'Consultation');
    http.expectOne({method: 'POST', url: base + 'services'}).flush(null);
    fixture.detectChanges();
    http.expectNone(req => req.method === 'GET' && req.url.startsWith(base + 'services'));
  });

  it('issues an invitation with the selected role and teams only once', async () => {
    const fixture = TestBed.createComponent(InvitationsComponent);
    fixture.detectChanges();
    http.expectOne(base + 'teams').flush([{id: 'north', name: 'North'}]);
    await fixture.whenStable();
    fixture.detectChanges();
    const teams = fixture.nativeElement.querySelector('select[multiple]') as HTMLSelectElement;
    teams.options[0].selected = true;
    teams.dispatchEvent(new Event('change'));
    submit(fixture.nativeElement, 'rep@example.test');
    const request = http.expectOne({method: 'POST', url: base + 'invitations'});
    expect(request.request.body).toEqual({
      email: 'rep@example.test', role: 'SALES_REPRESENTATIVE', permissions: [], teamIds: ['north']
    });
    request.flush({id: 'invitation', delivery: 'email'});
    submit(fixture.nativeElement, 'rep@example.test');
    http.expectNone({method: 'POST', url: base + 'invitations'});
  });

  it('accepts an invitation, clears the token and refreshes workspace membership', fakeAsync(() => {
    const fixture = TestBed.createComponent(AuthComponent);
    fixture.detectChanges();
    const input = submit(fixture.nativeElement, '  test-invitation  ');
    const request = http.expectOne({method: 'POST', url: '/api/invitations/accept'});
    expect(request.request.body).toEqual({token: 'test-invitation'});
    expect(input.value).toBe('');
    request.flush(null);
    flushMicrotasks();
    http.expectOne('/api/auth/me').flush(identity);
    flushMicrotasks();
    expect(fixture.componentInstance.session.message()).toContain('Invitation accepted');
  }));
});
