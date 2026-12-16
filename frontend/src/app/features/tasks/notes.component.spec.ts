import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { NotesComponent } from './notes.component';
import { InternalNote } from './work.models';

describe('Inline lead notes', () => {
  const url = '/api/workspaces/west/leads/lead/notes';
  const note: InternalNote = {
    id: 'first', body: 'Ask for Pat', authorLabel: 'Lee', createdAt: '2026-12-12T10:30:00Z',
    editedAt: null, redactedAt: null, internal: true, version: 0, canChange: false
  };
  let http: HttpTestingController;
  let invalidate: Subject<void>;
  let role: string;
  let fixture: ComponentFixture<NotesComponent>;
  let panel: HTMLElement;

  beforeEach(() => {
    role = 'SALES_REPRESENTATIVE';
    invalidate = new Subject<void>();
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(),
      {provide: SessionService, useValue: {
        workspaceId: () => 'west', membership: () => ({role}), invalidate,
        can: (permission: string) => permission === 'VIEW_SALES_DATA'
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  function mount(leadId = 'lead') {
    fixture = TestBed.createComponent(NotesComponent);
    fixture.componentRef.setInput('leadId', leadId);
    fixture.componentRef.setInput('conversationId', 'thread');
    panel = fixture.nativeElement;
    fixture.detectChanges();
    return http.expectOne({method: 'GET', url: '/api/workspaces/west/leads/' + leadId + '/notes'});
  }

  function show(notes: InternalNote[] = [], leadId = 'lead') {
    mount(leadId).flush(notes);
    fixture.detectChanges();
  }

  function button(label: string) {
    return Array.from(panel.querySelectorAll('button')).find(b => b.textContent?.includes(label))!;
  }

  function click(label: string) {
    button(label).click();
    fixture.detectChanges();
  }

  function type(text: string) {
    const field = panel.querySelector('textarea')!;
    field.value = text;
    field.dispatchEvent(new Event('input', {bubbles: true}));
    fixture.detectChanges();
  }

  it('focuses the private editor, enforces the existing limit and reserves plain Enter for newlines', () => {
    show();
    click('Add note');
    TestBed.tick();
    const field = panel.querySelector('textarea')!;
    expect(document.activeElement).toBe(field);
    expect(field.rows).toBe(4);
    expect(panel.textContent).toContain('Only visible to your team');
    const initialHeight = field.clientHeight;
    type('New line\n'.repeat(40));
    expect(field.clientHeight).toBeGreaterThan(initialHeight);
    expect(field.clientHeight).toBeLessThan(field.scrollHeight);
    type('');
    expect(field.clientHeight).toBe(initialHeight);
    for (const value of ['', ' \t\n ', 'x'.repeat(10001)]) {
      type(value);
      expect(button('Save note').disabled).toBeTrue();
      field.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', ctrlKey: true}));
    }
    type('x'.repeat(10000));
    expect(panel.querySelector('#note-count')?.textContent).toContain('10000 / 10000');
    expect(button('Save note').disabled).toBeFalse();
    type('First line\nSecond line');
    const enter = new KeyboardEvent('keydown', {key: 'Enter', cancelable: true});
    field.dispatchEvent(enter);
    expect(enter.defaultPrevented).toBeFalse();
    http.expectNone(url);
    const shortcut = new KeyboardEvent('keydown', {key: 'Enter', metaKey: true, cancelable: true});
    field.dispatchEvent(shortcut);
    expect(shortcut.defaultPrevented).toBeTrue();
    const post = http.expectOne({method: 'POST', url});
    expect(post.request.body).toEqual({body: field.value});
    post.flush({...note, body: field.value});
  });

  it('sends once per attempt, preserves failed drafts and safely retries an uncertain save', () => {
    show([note]);
    click('Add note');
    type('  Call tomorrow  ');
    const save = button('Save note');
    save.click();
    save.click();
    fixture.detectChanges();
    expect(save.disabled).toBeTrue();
    const post = http.expectOne({method: 'POST', url});
    const key = post.request.headers.get('Idempotency-Key');
    expect(key).toBeTruthy();
    post.error(new ProgressEvent('error'));
    fixture.detectChanges();
    expect(panel.querySelector('[role=alert]')).not.toBeNull();
    expect(panel.querySelector('textarea')?.value).toBe('  Call tomorrow  ');
    click('Save note');
    const retry = http.expectOne({method: 'POST', url});
    expect(retry.request.headers.get('Idempotency-Key')).toBe(key);
    retry.flush({...note, id: 'new', body: 'Call tomorrow'});
    fixture.detectChanges();
    expect(panel.querySelector('textarea')).toBeNull();
    expect(panel.querySelector('article')?.textContent).toContain('Call tomorrow');
    expect(panel.querySelector('h2')?.textContent).toContain('(2)');
    expect(panel.querySelector('[role=status]')).not.toBeNull();
  });

  it('shows three recent notes, preserving line breaks, redaction and access to older entries', () => {
    const long = 'Paragraph\n' + 'x'.repeat(200) + ' ending';
    const older = Array.from({length: 10}, (_, i) => ({...note, id: 'old-' + i, body: 'Older note ' + i}));
    show([{...note, body: long}, {...note, id: 'hidden', redactedAt: note.createdAt}, ...older]);
    expect(panel.querySelectorAll('article').length).toBe(3);
    expect(panel.textContent).toContain('Lee');
    expect(panel.querySelector('time')?.dateTime).toBe(note.createdAt);
    expect(panel.textContent).toContain('Redacted');
    expect(panel.textContent).not.toContain(note.body);
    expect(panel.textContent).not.toContain('ending');
    click('Read more');
    expect(panel.textContent).toContain(long);
    click('Show less');
    expect(panel.textContent).not.toContain('ending');
    click('View all notes (12)');
    expect(panel.querySelectorAll('article').length).toBe(10);
    click('Load more');
    expect(panel.querySelectorAll('article').length).toBe(12);
    expect(panel.textContent).toContain('Older note 9');
    click('Show less');
    expect(panel.querySelectorAll('article').length).toBe(3);
  });

  it('allows read-only viewers to retry retrieval without exposing mutation controls', () => {
    role = 'REPORTING_VIEWER';
    const pending = mount();
    expect(panel.querySelector('[role=status]')).not.toBeNull();
    pending.flush({}, {status: 404, statusText: 'Not Found'});
    fixture.detectChanges();
    expect(panel.querySelector('[role=alert]')?.textContent).toContain('unavailable');
    click('Refresh notes');
    http.expectOne({method: 'GET', url}).flush([{...note, canChange: true}]);
    fixture.detectChanges();
    expect(panel.textContent).toContain(note.body);
    expect(panel.querySelector('textarea,button:enabled')).toBeNull();
  });

  it('uses server edit rights and the note version without altering an open draft', () => {
    show([{...note, canChange: true}, {...note, id: 'another'}]);
    expect(panel.querySelectorAll('article button').length).toBe(2);
    click('Add note');
    type('Unfinished follow-up');
    click('Edit');
    const field = panel.querySelector('dialog textarea') as HTMLTextAreaElement;
    field.value = 'Updated context';
    field.dispatchEvent(new Event('input', {bubbles: true}));
    fixture.detectChanges();
    panel.querySelector<HTMLButtonElement>('dialog button.btn-primary')!.click();
    const edit = http.expectOne({method: 'PUT', url: url + '/first?version=0'});
    expect(edit.request.body).toEqual({body: 'Updated context'});
    edit.flush({...note, body: 'Updated context', editedAt: note.createdAt, version: 1, canChange: true});
    fixture.detectChanges();
    expect(panel.textContent).toContain('Updated context');
    expect(panel.textContent).toContain('Edited');
    expect(panel.querySelector('textarea')?.value).toBe('Unfinished follow-up');
  });

  it('retains the note if write permission expires and clears it on explicit cancellation', () => {
    show();
    click('Add note');
    type('Hold the quote');
    click('Save note');
    http.expectOne({method: 'POST', url}).flush({}, {status: 403, statusText: 'Forbidden'});
    fixture.detectChanges();
    expect(panel.querySelector('[role=alert]')?.textContent).toContain('permissions');
    expect(panel.querySelector('textarea')?.value).toBe('Hold the quote');
    click('Cancel');
    expect(panel.querySelector('textarea')).toBeNull();
    click('Add note');
    expect(panel.querySelector('textarea')?.value).toBe('');
  });

  it('replaces a stale read when the agent returns before a save finishes', () => {
    show([note]);
    click('Add note');
    type('Pending note');
    click('Save note');
    const post = http.expectOne({method: 'POST', url});
    fixture.destroy();
    const stale = mount();
    const created = {...note, id: 'new', body: 'Pending note'};
    post.flush(created);
    fixture.detectChanges();
    expect(stale.cancelled).toBeTrue();
    expect(panel.textContent).toContain(created.body);
    http.expectOne({method: 'GET', url}).flush([created, note]);
    fixture.detectChanges();
    expect(panel.querySelectorAll('article').length).toBe(2);
    expect(panel.querySelector('textarea')).toBeNull();
  });

  it('isolates a relinked lead and clears drafts on cancellation and session invalidation', () => {
    show();
    click('Add note');
    type('First draft');
    fixture.destroy();
    show([], 'other');
    expect(panel.querySelector('textarea')).toBeNull();
    click('Add note');
    type('Second draft');
    click('Cancel');
    fixture.destroy();
    show([], 'other');
    expect(panel.querySelector('textarea')).toBeNull();
    fixture.destroy();
    show();
    expect(panel.querySelector('textarea')?.value).toBe('First draft');
    click('Save note');
    const saving = http.expectOne({method: 'POST', url});
    fixture.destroy();
    invalidate.next();
    expect(saving.cancelled).toBeTrue();
    show();
    expect(panel.querySelector('textarea')).toBeNull();
  });
});
