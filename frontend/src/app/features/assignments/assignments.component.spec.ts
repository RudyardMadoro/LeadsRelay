import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { fakeAsync, TestBed, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/authentication/session.service';
import { AssignmentsComponent } from './assignments.component';
import { OwnershipComponent } from './ownership.component';

describe('Workspace assignments and handover', () => {
  const base = '/api/workspaces/west/';
  const owner = {membershipId: 'owner', displayName: 'Current owner'};
  const next = {membershipId: 'rep', displayName: 'New owner', email: 'rep@example.test'};
  const lead = {id: 'lead', title: 'Fibre', primaryOwner: owner, collaborators: [next], version: 3};
  const task = {id: 'task', title: 'Call', assigneeMembershipId: owner.membershipId,
    dueAt: '2026-12-12T09:00:00Z', workspaceTimezone: 'Africa/Johannesburg', version: 9, status: 'OPEN'};
  let http: HttpTestingController;
  let manager: boolean;

  beforeEach(() => {
    manager = true;
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([{path: 'unassigned', component: AssignmentsComponent}]),
      {provide: SessionService, useValue: {
        workspaceId: () => 'west',
        can: (name: string) => name === 'MANAGE_SALES' && manager,
        membership: () => ({role: manager ? 'SALES_MANAGER' : 'SALES_REPRESENTATIVE'})
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  function ownership() {
    const fixture = TestBed.createComponent(OwnershipComponent);
    fixture.componentRef.setInput('lead', lead);
    fixture.componentRef.setInput('tasks', [task, {...task, id: 'closed', status: 'COMPLETED'}]);
    fixture.detectChanges();
    return fixture;
  }

  it('hides assignment changes from representatives and does not fetch the eligible list', () => {
    manager = false;
    const fixture = ownership();
    expect(fixture.nativeElement.textContent).toContain(owner.displayName);
    expect(fixture.nativeElement.querySelector('button')).toBeNull();
  });

  it('posts one claim with its version and refreshes the filtered queue on conflict', async () => {
    manager = false;
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/unassigned?search=A%20%26%20B', AssignmentsComponent);
    const fixture = harness.fixture;
    const url = base + 'queues/unassigned?search=A+%26+B&page=0&size=20';
    const queued = {id: 'lead', title: 'Fibre', selfClaimEnabled: true, version: 6};
    http.expectOne(base + 'services?includeInactive=true').flush([]);
    http.expectOne(url).flush({items: [queued, {...queued, id: 'locked', selfClaimEnabled: false}], total: 2});
    fixture.detectChanges();
    const buttons = fixture.nativeElement.querySelectorAll('tbody button');
    expect(buttons.length).toBe(1);
    buttons[0].click();
    fixture.detectChanges();
    const confirm = fixture.nativeElement.querySelector('dialog .btn-primary');
    confirm.click();
    confirm.click();
    const claim = http.expectOne({method: 'POST', url: base + 'leads/lead/claim'});
    expect(claim.request.body).toEqual({version: 6});
    claim.flush({error: {message: 'Already claimed'}}, {status: 409, statusText: 'Conflict'});
    http.expectOne(url).flush({items: [], total: 0});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Already claimed');
    expect(fixture.nativeElement.querySelector('dialog')).toBeNull();
  });

  it('selects future task owners and sends one versioned transfer with the reason and only selected open tasks', fakeAsync(() => {
    const fixture = ownership();
    const component = fixture.componentInstance;
    component.open('transfer');
    fixture.detectChanges();
    tick();
    http.expectOne(base + 'assignments/eligible?leadId=lead&search=').flush([owner, next]);
    component.form.controls.target.setValue('rep');
    expect(component.assignees.map(person => person.membershipId)).toEqual(['rep', 'owner']);
    component.form.controls.retain.setValue(false);
    expect(component.assignees.map(person => person.membershipId)).toEqual(['rep']);
    component.submit('transfer');
    http.expectNone(base + 'leads/lead/transfer');
    component.form.controls.reason.setValue('  Moving teams ');
    component.changes.set('task', 'rep');
    component.changes.set('closed', 'rep');
    component.submit('transfer');
    const transfer = http.expectOne({method: 'POST', url: base + 'leads/lead/transfer'});
    expect(transfer.request.body).toEqual({
      version: 3, reason: 'Moving teams', retainPreviousAsCollaborator: false, membershipId: 'rep',
      taskReassignments: [{taskId: 'task', version: 9, membershipId: 'rep'}]
    });
    transfer.flush({error: {message: 'Task changed'}}, {status: 409, statusText: 'Conflict'});
    http.expectOne(base + 'leads/lead').flush({...lead, version: 4});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Task changed');
    expect(fixture.nativeElement.querySelector('dialog')).toBeNull();
  }));

  it('cancels stale representative searches and excludes current collaborators from add', fakeAsync(() => {
    const component = ownership().componentInstance;
    component.open('collaborators');
    tick();
    const first = http.expectOne(base + 'assignments/eligible?leadId=lead&search=');
    component.search.setValue('Pat');
    expect(first.cancelled).toBeTrue();
    tick(260);
    http.expectOne(base + 'assignments/eligible?leadId=lead&search=Pat').flush([owner, next, {membershipId:'pat', displayName:'Pat'}]);
    expect(component.reps().map(p => p.displayName)).toEqual(['Pat']);
    component.form.controls.target.setValue('pat');
    component.submit('collaborators');
    const request = http.expectOne({url: base + 'leads/lead/collaborators', method: 'POST'});
    expect(request.request.body).toEqual({membershipId: 'pat', version: 3});
    request.flush({...lead, version: 4});
  }));
});
