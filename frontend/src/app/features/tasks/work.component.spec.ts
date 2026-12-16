import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { RemindersService } from '../reminders/reminders.service';
import { LeadWorkComponent } from './lead-work.component';
import { NotesComponent } from './notes.component';
import { TaskEditorComponent } from './task-editor.component';
import { TaskListComponent } from './task-list.component';
import { isFollowUp, matchesState, WorkTask } from './work.models';

describe('Tasks and internal notes', () => {
  const lead = {id: 'lead', title: 'Fibre', collaborators: []};
  const person = {membershipId: 'rep', displayName: 'Pat'};
  const task: WorkTask = {
    id: 'task', leadId: 'lead', version: 6, taskType: 'FOLLOW_UP', priority: 'NORMAL',
    dueAt: '2026-12-12T22:30:00Z', workspaceTimezone: 'Africa/Johannesburg', status: 'OPEN',
    title: 'Call', assigneeMembershipId: 'rep', assigneeLabel: 'Pat', needsReassignment: false,
    completedAt: null, completedByLabel: '', cancelledAt: null, overdue: false
  };
  const base = '/api/workspaces/west/leads/';
  let http: HttpTestingController;
  let refresh: jasmine.Spy;
  beforeEach(() => {
    refresh = jasmine.createSpy('refresh');
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([]),
      {provide: RemindersService, useValue: {refresh}},
      {provide: SessionService, useValue: {
        workspaceId: () => 'west', can: (permission: string) => permission === 'VIEW_SALES_DATA',
        membership: () => ({role: 'SALES_REPRESENTATIVE'}), invalidate: new Subject<void>()
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('uses workspace dates and excludes closed tasks from open work', () => {
    const today = new Date('2026-12-13T03:00:00Z');
    expect(matchesState(task, 'today', today)).toBeTrue();
    expect(matchesState({...task, status: 'COMPLETED'}, 'today', today)).toBeFalse();
    expect(matchesState({...task, overdue: true}, 'upcoming', today)).toBeFalse();
    expect(isFollowUp(task)).toBeTrue();
    expect(isFollowUp({...task, taskType: 'CALL'})).toBeFalse();
  });

  it('creates work with an eligible assignee and no UTC conversion of the local input', () => {
    const fixture = TestBed.createComponent(TaskEditorComponent);
    fixture.componentRef.setInput('lead', lead);
    fixture.detectChanges();
    const editor = fixture.componentInstance;
    editor.form.patchValue({title: ' Call ', dueLocal: '2026-12-13T14:00'});
    editor.save();
    http.expectNone(base + 'lead/tasks');
    http.expectOne(base + 'lead/task-assignees').flush([person]);
    editor.save();
    editor.save();
    const request = http.expectOne({method: 'POST', url: base + 'lead/tasks'});
    expect(request.request.body).toEqual({
      title: 'Call', taskType: 'FOLLOW_UP', priority: 'NORMAL', dueLocal: '2026-12-13T14:00', assigneeMembershipId: 'rep'
    });
    request.flush(task);
  });

  it('edits a task in workspace time and passes the version when reassigning it', () => {
    const fixture = TestBed.createComponent(TaskEditorComponent);
    fixture.componentRef.setInput('task', task);
    fixture.detectChanges();
    http.expectOne(base + 'lead/task-assignees').flush([person, {membershipId: 'new', displayName: 'Lee'}]);
    const editor = fixture.componentInstance;
    expect(editor.form.controls.dueLocal.value).toBe('2026-12-13T00:30:00');
    editor.form.controls.assigneeMembershipId.setValue('new');
    editor.save();
    const request = http.expectOne({method: 'PUT', url: base + 'lead/tasks/task'});
    expect(request.request.body.version).toBe(6);
    expect(request.request.body.assigneeMembershipId).toBe('new');
    request.flush({...task, version: 7});
  });

  it('completes work once and refreshes the shared reminders', () => {
    const fixture = TestBed.createComponent(TaskListComponent);
    fixture.componentRef.setInput('tasks', [task]);
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector('.task-actions button');
    button.click();
    button.click();
    const request = http.expectOne({method: 'POST', url: base + 'lead/tasks/task/complete'});
    expect(request.request.body).toEqual({version: 6});
    request.flush({...task, status: 'COMPLETED'});
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('cancels old work and note reads when the lead changes, keeping the anchors available', () => {
    const fixture = TestBed.createComponent(LeadWorkComponent);
    fixture.componentRef.setInput('lead', lead);
    fixture.detectChanges();
    const tasks = http.expectOne(base + 'lead/tasks');
    const notes = http.expectOne(base + 'lead/notes');
    expect(fixture.nativeElement.querySelectorAll('#notes,#tasks,#ownership').length).toBe(3);
    fixture.componentRef.setInput('lead', {...lead, id: 'other'});
    fixture.detectChanges();
    expect(tasks.cancelled).toBeTrue();
    expect(notes.cancelled).toBeTrue();
    http.expectOne(base + 'other/tasks').flush([]);
    http.expectOne(base + 'other/notes').flush([]);
  });

  it('uses the internal note endpoint and never infers note ownership from a name', () => {
    const fixture = TestBed.createComponent(NotesComponent);
    fixture.componentRef.setInput('leadId', 'lead');
    fixture.detectChanges();
    const note = {id: 'note', body: 'Follow up', authorLabel: 'Pat', version: 2, internal: true};
    http.expectOne(base + 'lead/notes').flush([note]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('article button')).toBeNull();
    const component = fixture.componentInstance;
    component.draft.body.setValue('  Staff only ');
    component.post();
    const post = http.expectOne({method: 'POST', url: base + 'lead/notes'});
    expect(post.request.body).toEqual({body: 'Staff only'});
    post.flush({...note, id: 'my-note', body: 'Staff only', canChange: true});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Staff only');
    component.redact(component.items()![0]);
    http.expectOne({method: 'DELETE', url: base + 'lead/notes/my-note?version=2'})
      .flush({...note, id: 'my-note', body: '', redactedAt: '2026-12-13T14:00:00Z'});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Staff only');
    expect(fixture.nativeElement.textContent).toContain('Redacted');
  });
});
