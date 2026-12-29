import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { LeadDetailComponent } from '../leads/lead-detail.component';
import { RemindersService } from '../reminders/reminders.service';
import { InternalNote } from '../tasks/work.models';
import { inboxRoutes } from './inbox.routes';
import { ReplyComponent, templatePreview } from './reply.component';
import { ReplyEligibility, ReplyTemplate } from './inbox.models';

describe('Shared inbox', () => {
  const base = '/api/workspaces/west/inbox';
  const endpoint = base + '/selected';
  const textTemplate: ReplyTemplate = {
    name: 'follow_up', language: 'en', status: 'APPROVED', category: 'UTILITY',
    eligible: true, preview: 'Appointment {{1}}\nHello {{1}}',
    parameters: [{key: 'header.1', component: 'header', label: '1'}, {key: 'body.1', component: 'body', label: '1'}]
  };
  const allowed: ReplyEligibility = {
    sendingNumber: 'Example line', windowOpen: true, freeFormAllowed: true, templateAllowed: true,
    optedOut: false, dispatchPaused: false, reasons: [], templates: [textTemplate]
  };
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(),
      provideRouter([{path: 'inbox', children: inboxRoutes}, {path: 'leads/:id', component: LeadDetailComponent}]),
      {provide: RemindersService, useValue: {refresh: jasmine.createSpy()}},
      {provide: SessionService, useValue: {
        workspaceId: () => 'west', can: (permission: string) => permission === 'VIEW_SALES_DATA',
        membership: () => ({role: 'SALES_REPRESENTATIVE'}), invalidate: new Subject<void>()
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  function composer(eligibility = allowed) {
    const fixture = TestBed.createComponent(ReplyComponent);
    fixture.componentRef.setInput('id', 'selected');
    fixture.detectChanges();
    http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(eligibility);
    fixture.detectChanges();
    return fixture;
  }

  it('cancels a replaced thread, reuses its list, shows older messages in order and marks the selection read', async () => {
    const route = await RouterTestingHarness.create('/inbox/old?view=MINE');
    const stale = http.expectOne(base + '/old?page=0&size=50');
    const thread = {id: 'selected', channel: 'WHATSAPP', customer: 'Riley', receivingNumber: 'Office', sender: 'Riley'};
    http.expectOne(base + '?view=MINE&page=0&size=25').flush({items: [{...thread, unread: true}], total: 1, size: 25, page: 0});
    await route.navigateByUrl('/inbox/selected?view=MINE');
    expect(stale.cancelled).toBeTrue();
    expect(route.routeNativeElement!.querySelector('.unread')).not.toBeNull();
    http.expectOne(endpoint + '?page=0&size=50').flush({...thread, total: 2, size: 1, page: 0, messages: [
      {id: 'latest', direction: 'OUTBOUND', body: 'Reply', deliveryState: 'UNCERTAIN',
        reviewRequired: true, occurredAt: '2026-01-02T10:30:00Z'}
    ]});
    http.expectOne(endpoint + '/read').flush(null);
    route.detectChanges();
    http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(allowed);
    route.detectChanges();
    const screen = route.routeNativeElement!;
    expect(screen.querySelector('.unread')).toBeNull();
    const context = screen.querySelector('app-lead-context')!;
    expect(context.textContent).toContain('Link this conversation to a lead to add internal notes.');
    expect(context.querySelector('textarea')).toBeNull();
    expect(context.querySelector('app-notes button:enabled')).toBeNull();
    expect(screen.querySelector('.history')?.textContent).toContain('Check delivery');
    screen.querySelector<HTMLButtonElement>('.history button')!.click();
    http.expectOne(endpoint + '?page=1&size=1').flush({...thread, total: 2, size: 1, page: 1, messages: [
      {id: 'earlier', direction: 'INBOUND', body: 'Question', occurredAt: '2026-01-01T13:00:00Z',
        mediaState: 'AVAILABLE', attachmentId: 'attachment', filename: 'photo.jpg', referral: {headline: 'Advertisement'}}
    ]});
    route.detectChanges();
    const history = screen.querySelector('.history')!;
    expect(history.querySelectorAll('.day').length).toBe(2);
    expect(history.querySelector('.bubble')?.textContent).toContain('Question');
    expect(history.textContent).toContain('Advertisement');
    expect(history.querySelector('a')?.getAttribute('href')).toBe('/api/workspaces/west/attachments/attachment');
    expect(history.querySelector('.outbound')?.textContent).toContain('Reply');
  });

  describe('Internal notes in the selected conversation', () => {
    const filters = '?view=MINE&channel=WHATSAPP';
    const url = '/inbox/selected' + filters;
    const leads = '/api/workspaces/west/leads/';
    const lead = {
      id: 'solar', title: 'Solar quote', status: 'NEW', collaborators: [], intakeSource: 'WHATSAPP',
      service: {name: 'Solar', active: true}, contact: {displayName: 'Riley'}
    };
    const noteUrl = leads + lead.id + '/notes';
    const thread = {id: 'selected', channel: 'WHATSAPP', customer: 'Riley', receivingNumber: 'Office', sender: 'Riley'};
    const list = {items: [thread], total: 1, size: 25, page: 0};
    const previous: InternalNote = {
      id: 'previous', body: 'Call after four', authorLabel: 'Pat', createdAt: '2026-12-11T14:30:00Z',
      version: 0, internal: true, canChange: false, editedAt: null, redactedAt: null
    };
    let route: RouterTestingHarness;

    beforeEach(async () => {
      route = await RouterTestingHarness.create(url);
      http.expectOne(base + '?view=MINE&page=0&size=25&channel=WHATSAPP').flush(list);
    });

    function loadThread(id = thread.id, leadId = lead.id, rules = allowed) {
      const messages = Array.from({length: 20}, (_, i) => ({
        id: 'incoming-' + i, direction: 'INBOUND', body: 'Question ' + i, occurredAt: '2026-12-11T14:00:00Z'
      }));
      const path = base + '/' + id;
      http.expectOne(path + '?page=0&size=50').flush({...thread, id, leadId, total: messages.length, size: 50, page: 0, messages});
      http.expectOne(path + '/read').flush(null);
      route.detectChanges();
      http.expectOne(path + '/reply-eligibility?refreshTemplates=false').flush(rules);
      http.expectOne(leads + leadId).flush({...lead, id: leadId});
      route.detectChanges();
      http.expectOne(leads + leadId + '/tasks').flush([]);
      return http.expectOne({method: 'GET', url: leads + leadId + '/notes'});
    }

    function typeInto(selector: string, value: string) {
      const field = route.routeNativeElement!.querySelector<HTMLInputElement | HTMLTextAreaElement>(selector)!;
      field.value = value;
      field.dispatchEvent(new Event('input', {bubbles: true}));
      route.detectChanges();
      return field;
    }

    function clickNoteButton(label: string) {
      const buttons = route.routeNativeElement!.querySelectorAll<HTMLButtonElement>('app-notes button');
      Array.from(buttons).find(button => button.textContent?.includes(label))!.click();
      route.detectChanges();
    }

    it('saves only to the linked lead and keeps the chat, unsent reply, scroll, search and filters intact', () => {
      const screen = route.routeNativeElement!;
      screen.style.width = '1200px';
      screen.style.setProperty('--inbox-height', '640px');
      loadThread().flush([previous]);
      route.detectChanges();
      const context = screen.querySelector('app-lead-context')!;
      expect(context.querySelector('a[href="/leads/solar"]')?.textContent).toContain(lead.title);
      expect(context.textContent).not.toContain('View or add notes');
      expect(context.textContent).toContain(previous.body);
      const history = screen.querySelector<HTMLElement>('.history')!;
      history.scrollTop = 20;
      const position = history.scrollTop;
      expect(position).toBeGreaterThan(0);
      typeInto('input[type=search]', 'Rile');
      const reply = typeInto('app-reply textarea[aria-label="WhatsApp reply"]', 'Hello Riley');
      clickNoteButton('Add note');
      const body = 'Budget discussed\nPrepare revised quotation';
      const editor = typeInto('app-notes textarea', body);
      expect(context.textContent).toContain(previous.body);
      editor.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', ctrlKey: true, bubbles: true, cancelable: true}));
      const post = http.expectOne({method: 'POST', url: noteUrl});
      expect(post.request.body).toEqual({body});
      expect(post.request.headers.get('Idempotency-Key')).toBeTruthy();
      post.flush({...previous, id: 'new', body, canChange: true, createdAt: '2026-12-12T13:00:00Z'});
      route.detectChanges();
      expect(context.querySelector('textarea')).toBeNull();
      expect(context.textContent).toContain(body);
      expect(screen.querySelector('.history')).toBe(history);
      expect(history.scrollTop).toBe(position);
      expect(history.textContent).not.toContain(body);
      expect(screen.querySelector('app-reply textarea[aria-label="WhatsApp reply"]')).toBe(reply);
      expect(reply.value).toBe('Hello Riley');
      expect(screen.querySelector<HTMLInputElement>('input[type=search]')!.value).toBe('Rile');
      expect(screen.querySelector('nav a[aria-current]')?.textContent).toContain('Mine');
      expect(screen.querySelector('[aria-label="Channel"] .active')?.textContent).toContain('WhatsApp');
      expect(TestBed.inject(Router).url).toBe(url);
      http.expectNone(request => request.url.startsWith(base));

      screen.querySelector<HTMLButtonElement>('app-reply button.btn-primary')!.click();
      const send = http.expectOne(endpoint + '/replies');
      expect(send.request.body).toEqual({
        requestId: jasmine.any(String), kind: 'FREE_FORM', text: 'Hello Riley',
        templateName: null, language: null, parameters: {}
      });
      send.flush({state: 'QUEUED', correlationId: 'reference'});
      // Only an explicit customer reply refreshes the thread and its sending rules.
      http.expectOne(endpoint + '?page=0&size=50').flush({...thread, leadId: lead.id, total: 1, size: 50, page: 0,
        messages: [{id: 'reply', direction: 'OUTBOUND', body: 'Hello Riley', occurredAt: '2026-12-11T14:05:00Z'}]});
      http.expectOne(endpoint + '/read').flush(null);
      http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(allowed);
      route.detectChanges();
      expect(history.textContent).toContain('Hello Riley');
      expect(context.textContent).toContain(body);
    });

    it('shares notes both ways with lead details even when outbound dispatch is paused', async () => {
      loadThread(thread.id, lead.id, {...allowed, dispatchPaused: true, windowOpen: false,
        freeFormAllowed: false, templateAllowed: false}).flush([]);
      route.detectChanges();
      expect(route.routeNativeElement!.textContent).toContain('Outbound dispatch is paused');
      clickNoteButton('Add note');
      typeInto('app-notes textarea', 'Paused follow-up');
      clickNoteButton('Save note');
      const inboxPost = http.expectOne({method: 'POST', url: noteUrl});
      expect(inboxPost.request.body).toEqual({body: 'Paused follow-up'});
      const inboxNote = {...previous, body: inboxPost.request.body.body};
      inboxPost.flush(inboxNote);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector('app-notes')!.textContent).toContain(inboxNote.body);
      http.expectNone(endpoint + '/replies');

      await route.navigateByUrl('/leads/' + lead.id);
      const detail = leads + lead.id;
      const activity = detail + '/activity?page=0&size=10';
      const empty = {items: [], total: 0, page: 0, size: 10};
      http.expectOne('/api/workspaces/west/settings/lead-schema')
        .flush({services:[lead.service],fields:[],pipelines:[],defaultPipelineId:'sales'});
      http.expectOne(detail).flush(lead);
      http.expectOne(activity).flush(empty);
      route.detectChanges();
      http.expectOne(detail + '/tasks').flush([]);
      http.expectOne(detail + '/facebook-submissions').flush([]);
      http.expectOne(base + '?view=TEAM&page=0&size=25&leadId=solar').flush(list);
      http.expectOne({method: 'GET', url: noteUrl}).flush([inboxNote]);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector('#notes')!.textContent).toContain(inboxNote.body);
      typeInto('#notes textarea', 'Confirm installation date');
      clickNoteButton('Post internal note');
      const detailPost = http.expectOne({method: 'POST', url: noteUrl});
      expect(detailPost.request.body).toEqual({body: 'Confirm installation date'});
      const detailNote = {...previous, id: 'from-details', body: detailPost.request.body.body};
      detailPost.flush(detailNote);
      http.expectOne(activity).flush(empty);

      await route.navigateByUrl(url);
      http.expectOne(base + '?view=MINE&page=0&size=25&channel=WHATSAPP').flush(list);
      loadThread().flush([detailNote, inboxNote]);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector('app-notes')!.textContent).toContain(detailNote.body);
    });

    it('restores drafts only for the same conversation and isolates a delayed save from another lead', async () => {
      loadThread().flush([]);
      route.detectChanges();
      clickNoteButton('Add note');
      typeInto('app-notes textarea', 'First conversation only');
      await route.navigateByUrl('/inbox/second' + filters);
      loadThread('second', lead.id).flush([]);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector('app-notes textarea')).toBeNull();
      await route.navigateByUrl(url);
      loadThread().flush([]);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector<HTMLTextAreaElement>('app-notes textarea')!.value)
        .toBe('First conversation only');
      clickNoteButton('Save note');
      const pending = http.expectOne({method: 'POST', url: noteUrl});
      await route.navigateByUrl('/inbox/other' + filters);
      loadThread('other', 'another-lead').flush([previous]);
      route.detectChanges();
      clickNoteButton('Add note');
      typeInto('app-notes textarea', 'Other lead draft');
      const saved = {...previous, id: 'first', body: 'First conversation only'};
      pending.flush(saved);
      route.detectChanges();
      const notes = route.routeNativeElement!.querySelector('app-notes')!;
      expect(notes.textContent).not.toContain(saved.body);
      expect(notes.textContent).toContain(previous.body);
      expect(notes.querySelector('textarea')?.value).toBe('Other lead draft');
      await route.navigateByUrl(url);
      loadThread().flush([saved]);
      route.detectChanges();
      expect(route.routeNativeElement!.querySelector('app-notes textarea')).toBeNull();
      expect(route.routeNativeElement!.querySelector('app-notes')!.textContent).toContain(saved.body);
    });

    it('keeps chat and linked lead context usable when note retrieval fails', () => {
      loadThread().error(new ProgressEvent('error'));
      route.detectChanges();
      const screen = route.routeNativeElement!;
      expect(screen.querySelector('app-notes [role=alert]')).not.toBeNull();
      expect(screen.querySelector('app-lead-context')!.textContent).toContain(lead.title);
      expect(screen.querySelector('app-lead-context')!.textContent).toContain('No open tasks');
      expect(screen.querySelector('.history')!.textContent).toContain('Question 0');
      typeInto('app-reply textarea[aria-label="WhatsApp reply"]', 'Still here');
      expect(screen.querySelector<HTMLButtonElement>('app-reply button.btn-primary')!.disabled).toBeFalse();
    });

    it('keeps the narrow-screen sidebar usable without messaging eligibility or horizontal scrolling', () => {
      const screen = route.routeNativeElement!;
      screen.style.width = '340px';
      screen.style.setProperty('--inbox-height', '420px');
      loadThread(thread.id, lead.id, {...allowed, optedOut: true, windowOpen: false,
        freeFormAllowed: false, templateAllowed: false}).flush([{...previous, body: 'a'.repeat(1000)}]);
      route.detectChanges();
      const sidebar = screen.querySelector<HTMLElement>('app-thread aside')!;
      const history = screen.querySelector<HTMLElement>('.history')!;
      expect(sidebar.offsetWidth).toBe(0);
      screen.querySelector<HTMLButtonElement>('[aria-label="Show lead context"]')!.click();
      route.detectChanges();
      clickNoteButton('Read more');
      clickNoteButton('Add note');
      typeInto('app-notes textarea', 'Check the latest quote');
      expect(sidebar.offsetWidth).toBeGreaterThan(0);
      expect(sidebar.scrollWidth).toBeLessThanOrEqual(sidebar.clientWidth);
      expect(sidebar.scrollHeight).toBeGreaterThan(sidebar.clientHeight);
      clickNoteButton('Save note');
      const post = http.expectOne({method: 'POST', url: noteUrl});
      post.flush({...previous, id: 'saved', body: post.request.body.body});
      route.detectChanges();
      sidebar.querySelector('button')!.click();
      route.detectChanges();
      expect(history.offsetWidth).toBeGreaterThan(0);
      expect(history.textContent).not.toContain('Check the latest quote');
      http.expectNone(endpoint + '/replies');
    });
  });

  it('prevents duplicate requests and locks an uncertain send until the draft is cleared', () => {
    const fixture = composer();
    const c = fixture.componentInstance;
    c.fields.text.setValue('Please confirm');
    c.send();
    c.send();
    const queued = http.expectOne(endpoint + '/replies');
    expect(queued.request.body.requestId).toBeTruthy();
    expect(queued.request.body.templateName).toBeNull();
    queued.flush({}, {status: 504, statusText: 'Timeout'});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Delivery is uncertain');
    expect(c.canSend()).toBeFalse();
    c.send();
    c.discard();
    expect(c.fields.text.value).toBe('');
    http.expectNone(endpoint + '/replies');
  });

  it('sends exact approved component parameter keys and language when the free-form window closes', () => {
    const c = composer({...allowed, windowOpen: false, freeFormAllowed: false}).componentInstance;
    expect(c.fields.kind.value).toBe('TEMPLATE');
    expect(c.canSend()).toBeFalse();
    c.fields.choice.setValue(c.key(textTemplate));
    const params = {'header.1': 'Monday', 'body.1': 'Sam $& {{1}}'};
    c.fields.parameters.setValue(Object.values(params));
    expect(templatePreview(textTemplate, params)).toBe('Appointment Monday\nHello Sam $& {{1}}');
    c.send();
    const queued = http.expectOne(endpoint + '/replies');
    expect(queued.request.body).toEqual({
      requestId: jasmine.any(String), kind: 'TEMPLATE', templateName: 'follow_up', language: 'en',
      parameters: params, text: null
    });
    queued.flush({state: 'UNCERTAIN', reviewRequired: true, correlationId: 'reference'});
    c.send();
    http.expectNone(endpoint + '/replies');
  });

  it('requires a fresh choice after queuing or discarding a template without parameters', () => {
    const template = {...textTemplate, parameters: [], preview: 'Thank you'};
    const rules = {...allowed, freeFormAllowed: false, templates: [template]};
    const c = composer(rules).componentInstance;
    expect(c.canSend()).toBeFalse();
    c.fields.choice.setValue(c.key(template));
    c.send();
    http.expectOne(endpoint + '/replies').flush({state: 'QUEUED', correlationId: 'reference'});
    c.check();
    http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(rules);
    expect(c.canSend()).toBeFalse();
    c.send();
    http.expectNone(endpoint + '/replies');
    c.fields.choice.setValue(c.key(template));
    c.send();
    http.expectOne(endpoint + '/replies').flush({state: 'UNCERTAIN', correlationId: 'reference'});
    c.discard();
    expect(c.canSend()).toBeFalse();
    expect(c.fields.choice.value).toBe('');
  });

  it('blocks opted-out sends and rechecks eligibility after recording explicit consent', () => {
    const fixture = composer({...allowed, optedOut: true, freeFormAllowed: false, templateAllowed: false,
      canRecordConsent: true, canReconsent: true});
    const c = fixture.componentInstance;
    expect(fixture.nativeElement.textContent).toContain('opted out');
    c.fields.text.setValue('Hello');
    c.send();
    http.expectNone(endpoint + '/replies');
    const form = c.evidence()!.form;
    expect(form.controls.preference.value).toBe('');
    c.record();
    http.expectNone(endpoint + '/messaging-preferences');
    form.patchValue({preference: 'OPT_IN', scope: 'WHATSAPP_ALL', source: 'WRITTEN',
      evidenceAt: '2020-05-01T12:34', reason: 'Signed request'});
    c.record();
    const consent = http.expectOne(endpoint + '/messaging-preferences');
    expect(consent.request.body).toEqual(jasmine.objectContaining({preference: 'OPT_IN', scope: 'WHATSAPP_ALL',
      source: 'WRITTEN', evidenceAt: new Date('2020-05-01T12:34').toISOString(), reason: 'Signed request'}));
    consent.flush({});
    http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(allowed);
    expect(c.canSend()).toBeTrue();
  });
});
