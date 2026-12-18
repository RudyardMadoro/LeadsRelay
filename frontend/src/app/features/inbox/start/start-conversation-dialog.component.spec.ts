import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, fakeAsync, TestBed, tick } from '@angular/core/testing';
import { SessionService } from '../../../core/authentication/session.service';
import { ReplyTemplate } from '../inbox.models';
import { Resolution } from './start-conversation-api.service';
import { StartConversationDialogComponent } from './start-conversation-dialog.component';
import { templatePreview } from './template-composer.component';

describe('Start conversation', () => {
  const inbox = '/api/workspaces/west/inbox/';
  const recipients = inbox + 'recipients?search=&page=0&size=8';
  const resolve = inbox + 'resolve';
  const initiate = inbox + 'initiate';
  const person = {contactId: 'sam', leadId: 'roof', title: 'Repair roof', name: 'Sam Jones', companyName: 'Gardens',
    phone: '0641727623', stage: 'NEW', service: 'Repairs', owner: 'Pat', hasConversation: false};
  const template: ReplyTemplate = {
    name: 'consultation', language: 'en', status: 'APPROVED', category: 'UTILITY', eligible: true, templateVersion: 'v3',
    preview: 'Hello {{first_name}}, about {{project}}',
    parameters: [{key: 'first_name', label: 'first_name', component: 'body'}, {key: 'project', label: 'project', component: 'body'}]
  };
  const rules = {
    sendingNumber: 'Office', windowOpen: false, optedOut: false, consentRecorded: true, freeFormAllowed: false,
    templateAllowed: true, dispatchPaused: false, reasons: [], templates: [template, {...template, language: 'sw'},
      {...template, name: 'draft', status: 'PENDING', eligible: false}]
  };
  const office = {id: 'office', displayName: 'Main office', number: '+27777777777', status: 'Connected', eligible: true};
  const ready: Resolution = {
    recipient: person, countries: ['ZA', 'ZW'], countryCode: 'ZA', phones: [person.phone], normalizedPhone: '+27641727623',
    canEdit: true, connections: [office], connectionId: office.id, eligibility: rules, consent: 'OPT_IN',
    fields: {first_name: 'Sam', service: 'Repairs', custom_job: 'Design work'}
  };
  let fixture: ComponentFixture<StartConversationDialogComponent>;
  let dialog: StartConversationDialogComponent;
  let screen: HTMLElement;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(),
      {provide: SessionService, useValue: {workspaceId: () => 'west'}}
    ]});
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(StartConversationDialogComponent);
    dialog = fixture.componentInstance;
    screen = fixture.nativeElement;
  });

  afterEach(() => http.verify());

  function lead(changes: Partial<Resolution> = {}) {
    fixture.componentRef.setInput('leadId', person.leadId);
    fixture.detectChanges();
    const lookup = http.expectOne(resolve);
    expect(lookup.request.body).toEqual(jasmine.objectContaining({leadId: person.leadId, channel: 'WHATSAPP'}));
    lookup.flush({...ready, ...changes});
    fixture.detectChanges();
  }

  function button(label: string) {
    return Array.from(screen.querySelectorAll('button')).find(b => b.textContent?.trim() === label)!;
  }

  function click(label: string) {
    button(label).click();
    fixture.detectChanges();
  }

  function enter(selector: string, value: string) {
    const element = screen.querySelector<HTMLInputElement | HTMLSelectElement>(selector)!;
    element.value = value;
    element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', {bubbles: true}));
    fixture.detectChanges();
  }

  function prepare() {
    dialog.template.choice.setValue('consultation|en');
    dialog.template.parameters.at(1).setValue('roof');
    fixture.detectChanges();
  }

  it('searches the workspace on the server, cancels stale queries, paginates and closes without creating a thread', fakeAsync(() => {
    const closed = jasmine.createSpy();
    dialog.closed.subscribe(closed);
    fixture.detectChanges();
    const stale = http.expectOne(recipients);
    enter('input[type=search]', 'Sam');
    tick(200);
    expect(stale.cancelled).toBeTrue();
    enter('input[type=search]', '+27 64');
    tick(299);
    http.expectNone(req => req.url.includes('/recipients'));
    tick(1);
    http.expectOne(inbox + 'recipients?search=%2B27%2064&page=0&size=8').flush({items: [person], page: 0, total: 9, size: 8});
    fixture.detectChanges();
    click('Next');
    http.expectOne(inbox + 'recipients?search=%2B27%2064&page=1&size=8').flush({items: [person], page: 1, total: 9, size: 8});
    fixture.detectChanges();
    click('Select');
    const request = http.expectOne(resolve);
    expect(request.request.body.contactId).toBe('sam');
    request.flush(ready);
    fixture.detectChanges();
    click('Cancel');
    expect(closed).toHaveBeenCalledTimes(1);
    http.expectNone(initiate);
    fixture.destroy();
  }));

  it('requires explicit selection when the contact has two opportunities and respects conflicting thread links', () => {
    fixture.componentRef.setInput('contactId', person.contactId);
    fixture.detectChanges();
    http.expectOne(recipients + '&contactId=sam').flush({items: [person, {...person, leadId: 'floor', title: 'Replace floor'}],
      page: 0, total: 2, size: 8});
    fixture.detectChanges();
    http.expectNone(resolve);
    screen.querySelector<HTMLButtonElement>('[aria-label="Select Sam Jones Replace floor"]')!.click();
    const second = http.expectOne(resolve);
    expect(second.request.body.leadId).toBe('floor');
    second.flush({...ready, conflict: 'Another opportunity is linked. Ask a manager to review.', conversationId: 'first'});
    fixture.detectChanges();
    expect(screen.textContent).toContain('Ask a manager');
    expect(button('Send message').disabled).toBeTrue();
    const open = jasmine.createSpy();
    dialog.openConversation.subscribe(open);
    click('Open existing conversation');
    expect(open).toHaveBeenCalledOnceWith('first');
    http.expectNone(initiate);
  });

  it('preselects a sole opportunity for a contact without auto-sending', () => {
    fixture.componentRef.setInput('contactId', person.contactId);
    fixture.detectChanges();
    http.expectOne(recipients + '&contactId=sam').flush({items: [person], page: 0, total: 1, size: 8});
    const request = http.expectOne(resolve);
    expect(request.request.body.leadId).toBe('roof');
    request.flush(ready);
    fixture.detectChanges();
    expect(screen.textContent).toContain('Sam Jones');
    http.expectNone(initiate);
  });

  it('preselects a lead, renders the approved template from fields and emits one queued thread on double click', () => {
    lead();
    expect(screen.textContent).toContain('Sam Jones');
    expect(screen.textContent).toContain('+27641727623');
    expect(screen.textContent).toContain('Owner · Pat');
    expect(screen.textContent).not.toContain('draft');
    expect(screen.querySelectorAll<HTMLInputElement>('[name="messageType"]')[1].disabled).toBeTrue();
    const composer = 'app-template-composer ';
    enter(composer + 'input[type=search]', 'consult');
    enter(composer + '.filters select', 'sw');
    enter('app-template-composer > label > select', 'consultation|sw');
    expect(button('Send message').disabled).toBeTrue();
    expect(screen.querySelector('.preview')!.textContent).toContain('Hello Sam, about [project]');
    enter(composer + 'select[aria-label="Fill body project from field"]', 'custom_job');
    expect(screen.querySelector('.preview')!.textContent).toContain('Hello Sam, about Design work');
    const open = jasmine.createSpy();
    dialog.openConversation.subscribe(open);
    const send = button('Send message');
    send.click();
    send.click();
    const request = http.expectOne(initiate);
    expect(request.request.headers.get('Idempotency-Key')).toBeTruthy();
    expect(request.request.body).toEqual(jasmine.objectContaining({
      channel: 'WHATSAPP', connectionId: 'office', contactId: 'sam', leadId: 'roof', normalizedPhone: '+27641727623',
      kind: 'TEMPLATE', text: null, templateName: template.name, language: 'sw', parameters: {first_name: 'Sam', project: 'Design work'},
      templateVersion: 'v3', requestId: request.request.headers.get('Idempotency-Key')
    }));
    expect(open).not.toHaveBeenCalled();
    request.flush({state: 'QUEUED', conversationId: 'new'});
    expect(open).toHaveBeenCalledOnceWith('new');
  });

  it('requires a reason and explicit action to link an existing conversation', () => {
    lead({conversationId: 'existing', currentLeadId: 'prior', currentTitle: 'Roof inspection',
      conflict: 'Review the link.', canLink: true});
    const action = 'Link conversation to this opportunity';
    expect(button(action).disabled).toBeTrue();
    enter('details input', 'Manager verified opportunity');
    click(action);
    const link = http.expectOne(inbox + 'existing/link');
    expect(link.request.body).toEqual({leadId: person.leadId, expectedLeadId: 'prior',
      expectUnlinked: false, reason: 'Manager verified opportunity'});
    link.flush(null);
    http.expectOne(resolve).flush({...ready, conversationId: 'existing'});
    http.expectNone(initiate);
  });

  it('reuses an existing active thread and queues a free-form message only while permitted', () => {
    lead({conversationId: 'existing', eligibility: {...rules, freeFormAllowed: true, windowOpen: true,
      windowExpiresAt: new Date(Date.now() + 3600000).toISOString()}});
    expect(screen.textContent).toContain('existing conversation');
    enter('textarea', '  Thank you  ');
    click('Send message');
    const request = http.expectOne(initiate);
    expect(request.request.body).toEqual(jasmine.objectContaining({kind: 'FREE_FORM', conversationId: 'existing',
      text: 'Thank you', templateName: null, parameters: {}}));
    request.flush({conversationId: 'existing', state: 'QUEUED'});
  });

  it('preserves draft values on a conflict and locks sending on a lost response', () => {
    lead();
    prepare();
    dialog.send();
    const request = http.expectOne(initiate);
    request.flush({error: {message: 'Refresh to review the conversation.'}}, {status: 409, statusText: 'Conflict'});
    fixture.detectChanges();
    expect(screen.textContent).toContain('Refresh to review');
    dialog.refresh();
    http.expectOne(resolve).flush(ready);
    fixture.detectChanges();
    expect(screen.querySelector('.preview')!.textContent).toContain('about roof');
    dialog.send();
    const retry = http.expectOne(initiate);
    expect(retry.request.body.requestId).toBe(request.request.body.requestId);
    retry.flush({}, {status: 504, statusText: 'Timeout'});
    fixture.detectChanges();
    expect(screen.textContent).toContain('outcome is uncertain');
    dialog.send();
    http.expectNone(initiate);
    dialog.refresh();
    http.expectOne(resolve).flush(ready);
    fixture.detectChanges();
    http.expectNone(initiate);
    click('Retry same message');
    const verified = http.expectOne(initiate);
    expect(verified.request.body).toEqual(request.request.body);
    verified.flush({conversationId: 'new', state: 'QUEUED'});
  });

  it('offers history instead of a retry when a lost send response is followed by a matching thread', () => {
    lead();
    prepare();
    dialog.send();
    http.expectOne(initiate).error(new ProgressEvent('error'));
    dialog.refresh();
    http.expectOne(resolve).flush({...ready, conversationId: 'existing'});
    fixture.detectChanges();
    const open = jasmine.createSpy();
    dialog.openConversation.subscribe(open);
    expect(button('Retry same message')).toBeUndefined();
    click('Open existing conversation');
    expect(open).toHaveBeenCalledOnceWith('existing');
    http.expectNone(initiate);
  });

  it('normalizes local numbers on the server and rechecks when the phone or business number changes', () => {
    lead({countryCode: undefined, normalizedPhone: undefined, phoneError: 'Select a country.', eligibility: undefined});
    expect(button('Send message').disabled).toBeTrue();
    enter('.alert select', 'ZA');
    const local = http.expectOne(resolve);
    expect(local.request.body.countryCode).toBe('ZA');
    local.flush({...ready, phones: [person.phone, '+263771234567']});
    fixture.detectChanges();
    enter('label.mt-2 select', '+263771234567');
    const next = http.expectOne(resolve);
    expect(next.request.body.phone).toBe('+263771234567');
    next.flush({...ready, connections: [office, {...office, id: 'other'}]});
    fixture.detectChanges();
    enter('.sender select', 'other');
    const changed = http.expectOne(resolve);
    expect(changed.request.body.connectionId).toBe('other');
    changed.flush({...ready, connectionId: 'other', conflict: 'Identity needs review.'});
    http.expectNone(initiate);
  });

  it('allows authorised staff to add a missing phone without granting consent', () => {
    lead({recipient: {...person, phone: undefined}, phones: [], phoneError: 'Add a number', normalizedPhone: undefined, eligibility: undefined});
    click('Edit phone number');
    enter('input[type=tel]', '+263771234567');
    click('Save number');
    const patch = http.expectOne({url: inbox + 'recipients/sam/phone', method: 'PATCH'});
    expect(patch.request.body.phone).toBe('+263771234567');
    patch.flush({phone: '+263771234567'});
    http.expectOne(resolve).flush({...ready, consent: 'UNKNOWN', eligibility: {...rules, consentRecorded: false, templateAllowed: false}});
    fixture.detectChanges();
    expect(screen.textContent).toContain('Customer permission');
    expect(button('Send message').disabled).toBeTrue();
    http.expectNone(initiate);
  });

  it('requires explicit consent evidence and rechecks eligibility before composing', () => {
    lead({consent: 'UNKNOWN', eligibility: {...rules, templateAllowed: false, consentRecorded: false}});
    click('Record consent');
    const form = 'app-consent-form ';
    expect(screen.querySelector<HTMLSelectElement>(form + 'select')!.value).toBe('');
    enter(form + '[formControlName="preference"]', 'OPT_IN');
    click('Save preference');
    http.expectNone(inbox + 'recipients/sam/consent');
    enter(form + '[formControlName="scope"]', 'WHATSAPP_UTILITY');
    enter(form + '[formControlName="source"]', 'TELEPHONE');
    enter(form + '[formControlName="reason"]', 'Call log 317');
    enter(form + '[formControlName="evidenceAt"]', '2023-06-01T15:14');
    click('Save preference');
    const request = http.expectOne(inbox + 'recipients/sam/consent');
    expect(request.request.body).toEqual(jasmine.objectContaining({leadId: 'roof', normalizedPhone: '+27641727623',
      preference: 'OPT_IN', scope: 'WHATSAPP_UTILITY', source: 'TELEPHONE', reason: 'Call log 317',
      evidenceAt: new Date('2023-06-01T15:14').toISOString()}));
    request.flush({});
    http.expectOne(resolve).flush(ready);
    fixture.detectChanges();
    expect(screen.textContent).toContain('Consent recorded');
    http.expectNone(initiate);
  });

  for (const [reason, changes] of Object.entries<Partial<Resolution>>({
    'an opt-out': {consent: 'OPT_OUT'},
    'no permission': {consent: 'UNKNOWN', eligibility: {...rules, consentRecorded: false}},
    'a disconnected account': {connections: []},
    'a restricted business': {connections: [{...office, eligible: false, status: 'Restricted'}]},
    'no templates': {eligibility: {...rules, templateAllowed: false, templates: []}},
    'an expired window': {eligibility: {...rules, windowOpen: false}}
  })) {
    it('blocks ineligible sending for ' + reason, () => {
      lead(changes);
      dialog.kind.set('FREE_FORM');
      dialog.text.setValue('Hello');
      dialog.send();
      if (reason !== 'an expired window') {
        dialog.kind.set('TEMPLATE');
        if (reason !== 'no templates') prepare();
        dialog.send();
      }
      if (reason === 'an opt-out') expect(button('Record consent')).toBeUndefined();
      http.expectNone(initiate);
    });
  }

  it('uses the approved component order even with repeated header, body and button indices', () => {
    expect(templatePreview({...template, preview: '{{1}} / {{1}} / {{1}} / {{1}}',
      parameterOrder: ['header.1','body.1','body.1','button.0.1']},
    {'header.1': 'Quote', 'body.1': '$& {{1}}', 'button.0.1': 'order'})).toBe('Quote / $& {{1}} / $& {{1}} / order');
  });
});
