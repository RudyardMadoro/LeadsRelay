import { TestBed, fakeAsync, flushMicrotasks } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter, Router } from '@angular/router';
import { SessionService } from './session.service';
import { sessionInterceptor } from '../interceptors/session.interceptor';
import { WorkspaceApi } from '../workspace/workspace-api';
import { landing, navigation, pages } from '../permissions/navigation';
import { routes } from '../../app.routes';

describe('Session and tenant boundaries', () => {
  const member = {workspaceId:'one', workspaceName:'First', role:'SALES_REPRESENTATIVE', status:'ACTIVE',
    permissions:['VIEW_SALES_DATA'], managedTeamCount:0};
  const admin = {...member, workspaceId:'two', workspaceName:'Second', role:'WORKSPACE_ADMIN',
    permissions:['MANAGE_USERS','MANAGE_TEAMS']};
  const identity = {user:{id:'user', email:'test@example.test', displayName:'Taylor'}, activeWorkspaceId:'one',
    memberships:[member, admin, {...member, workspaceId:'three', status:'SUSPENDED'}]};
  let session: SessionService;
  let http: HttpTestingController;
  let api: WorkspaceApi;
  let navigate: jasmine.Spy;

  beforeEach(() => {
    TestBed.configureTestingModule({providers:[
      provideRouter([]), provideHttpClient(withInterceptors([sessionInterceptor])), provideHttpClientTesting()
    ]});
    session = TestBed.inject(SessionService);
    api = TestBed.inject(WorkspaceApi);
    http = TestBed.inject(HttpTestingController);
    navigate = spyOn(TestBed.inject(Router), 'navigateByUrl').and.resolveTo(true);
  });
  afterEach(() => http.verify());

  function restore() {
    void session.restore();
    const me = http.expectOne('/api/auth/me');
    expect(me.request.withCredentials).toBeTrue();
    me.flush(identity);
    flushMicrotasks();
  }

  it('restores active memberships and never switches to a suspended workspace', fakeAsync(() => {
    restore();
    expect(session.memberships()).toEqual([member, admin]);
    void session.choose('three');
    flushMicrotasks();
    http.expectNone('/api/auth/workspace');
    expect(session.workspaceId()).toBe('one');
  }));

  it('cancels old records, refreshes grants and blocks delayed writes to the previous workspace', fakeAsync(() => {
    restore();
    const next = jasmine.createSpy();
    api.get('leads').subscribe(next);
    const old = http.expectOne('/api/workspaces/one/leads');
    const delayed = api.post('teams', {name:'Team'});
    void session.choose('two');
    flushMicrotasks();
    expect(old.cancelled).toBeTrue();
    expect(next).not.toHaveBeenCalled();
    const choose = http.expectOne('/api/auth/workspace');
    expect(choose.request.body).toEqual({workspaceId:'two'});
    choose.flush(null);
    flushMicrotasks();
    http.expectOne('/api/auth/me').flush({...identity, activeWorkspaceId:'two'});
    flushMicrotasks();
    expect(session.workspaceId()).toBe('two');
    expect(session.can('VIEW_SALES_DATA')).toBeFalse();
    expect(landing(session.membership())).toBe('/users');
    const denied = jasmine.createSpy();
    delayed.subscribe({error:denied});
    expect(denied).toHaveBeenCalled();
    http.expectNone('/api/workspaces/one/teams');
    api.get('members').subscribe();
    http.expectOne('/api/workspaces/two/members').flush([]);
  }));

  it('does not discard a dirty editor when its navigation guard cancels the switch', fakeAsync(() => {
    restore();
    navigate.and.resolveTo(false);
    void session.choose('two');
    flushMicrotasks();
    expect(session.workspaceId()).toBe('one');
    http.expectNone('/api/auth/workspace');
  }));

  it('expires the identity and cancels sibling requests on a scoped 401', fakeAsync(() => {
    restore();
    api.get('contacts').subscribe();
    const sibling = http.expectOne('/api/workspaces/one/contacts');
    api.get('leads').subscribe({error: () => undefined});
    http.expectOne('/api/workspaces/one/leads').flush({}, {status:401,statusText:'Expired'});
    flushMicrotasks();
    expect(session.me()).toBeNull();
    expect(sibling.cancelled).toBeTrue();
    expect(navigate).toHaveBeenCalledWith('/login', {replaceUrl:true});
  }));

  it('never attaches credentials to third-party URLs', () => {
    TestBed.inject(HttpClient).get('https://example.test/public').subscribe();
    const other = http.expectOne('https://example.test/public');
    expect(other.request.withCredentials).toBeFalse();
    other.flush({});
  });

  it('opens the sales summary by default and keeps reporting-only members on analytics', () => {
    const reporting = {...member, permissions:['REPORT_TEAM']};
    const both = {...member, permissions:['VIEW_SALES_DATA', 'REPORT_TEAM']};
    const paths = (current: typeof member) => navigation(current).flatMap(group => group.items.map(item => item.path));
    expect(landing(member)).toBe('/dashboard');
    expect(paths(member)).toContain('dashboard');
    expect(paths(member)).not.toContain('analytics');
    expect(landing(reporting)).toBe('/analytics');
    expect(paths(reporting)).not.toContain('dashboard');
    expect(landing(both)).toBe('/dashboard');
    expect(paths(both)).toEqual(jasmine.arrayContaining(['dashboard', 'analytics', 'reports']));
  });

  it('limits menu visibility and guards every configured destination', () => {
    const items = navigation(admin).flatMap(group => group.items.map(page => page.path));
    expect(items).toContain('users');
    expect(items).toContain('integrations/facebook');
    expect(items).not.toContain('dashboard');
    expect(items).not.toContain('integrations/webhooks');
    const children = routes.find(route => route.loadComponent)?.children ?? [];
    for (const page of pages) {
      const destination = children.find(route => route.path === page.path);
      expect(destination?.data?.['access']).withContext(page.path).toBe(page.access);
      expect(destination?.canActivate?.length).toBeGreaterThan(0);
      expect(!!destination?.loadComponent || !!destination?.loadChildren).toBeTrue();
    }
  });
});
