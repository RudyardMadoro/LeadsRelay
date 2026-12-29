import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { NavigationEnd, provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { filter, firstValueFrom, Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { ContactsComponent } from '../contacts/contacts.component';
import { CreateLeadComponent } from '../leads/create-lead.component';
import { LeadDetailComponent } from '../leads/lead-detail.component';
import { LeadsComponent } from '../leads/leads.component';
import { RemindersService } from '../reminders/reminders.service';
import { InboxComponent } from './inbox.component';
import { inboxRoutes } from './inbox.routes';

// Exercise the routed Angular screens and HTTP contracts in the browser. No
// provider, phone book, or shared test workspace is contacted by these flows.
describe('Outbound conversation entry points', () => {
  const base = '/api/workspaces/west/';
  const inbox = base + 'inbox';
  const list = inbox + '?view=TEAM&page=0&size=25';
  const search = inbox + '/recipients?search=&page=0&size=8';
  const detail = base + 'leads/lead';
  const contact = {id: 'pat', displayName: 'Pat Sample', phone: '+27641727623', email: null, companyName: null};
  const service = {id: 'service', name: 'Kitchens', active: true};
  const schema = {services:[service],fields:[],pipelines:[],defaultPipelineId:'sales'};
  const lead = {id: 'lead', contact, service, title: 'Manual enquiry', status: 'NEW', version: 1,
    collaborators: [], intakeSource: 'MANUAL', createdAt: '2025-01-01T10:00:00Z'};
  const recipient = {leadId: lead.id, contactId: contact.id, name: contact.displayName, phone: contact.phone,
    title: lead.title, service: service.name, hasConversation: false};
  const template = {name: 'follow_up', language: 'en', status: 'APPROVED', category: 'UTILITY', eligible: true,
    templateVersion: 'version-1',
    preview: 'Hello {{first_name}}', parameters: [{key: 'first_name', component: 'body', label: 'first_name'}]};
  const rules = {sendingNumber: 'Office', windowOpen: false, freeFormAllowed: false, templateAllowed: true,
    optedOut: false, consentRecorded: true, dispatchPaused: false, reasons: [], templates: [template]};
  const resolution = {recipient, phones: [contact.phone], normalizedPhone: contact.phone,
    consent: 'OPT_IN', fields: {first_name: 'Pat'}, countries: ['ZA'], connectionId: 'office',
    connections: [{id: 'office', displayName: 'Office', number: '+27110000000', status: 'CONNECTED', eligible: true}],
    eligibility: rules};
  const empty = {items: [], total: 0, page: 0, size: 25};
  const thread = {id: 'selected', channel: 'WHATSAPP', customer: contact.displayName, sender: contact.phone,
    linkState: 'LINKED', leadTitle: lead.title, leadId: lead.id, owner: 'Jamie', receivingNumber: 'Office'};
  const message = {id: 'first', direction: 'OUTBOUND', deliveryState: 'QUEUED', body: 'Hello Pat',
    occurredAt: '2025-01-02T10:00:00Z', templateName: template.name};
  const selected = inbox + '/selected';
  const eligibility = selected + '/reply-eligibility?refreshTemplates=false';
  let http: HttpTestingController;
  let route: RouterTestingHarness;
  let router: Router;

  beforeEach(async () => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(),
      provideRouter([
        {path: 'inbox', children: inboxRoutes}, {path: 'contacts', component: ContactsComponent},
        {path: 'leads', component: LeadsComponent}, {path: 'leads/new', component: CreateLeadComponent},
        {path: 'leads/:id', component: LeadDetailComponent}
      ]),
      {provide: RemindersService, useValue: {refresh: jasmine.createSpy()}},
      {provide: SessionService, useValue: {
        workspaceId: () => 'west', can: (permission: string) => permission === 'VIEW_SALES_DATA',
        membership: () => ({role: 'SALES_REPRESENTATIVE'}), invalidate: new Subject<void>()
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
    router = TestBed.inject(Router);
    route = await RouterTestingHarness.create();
  });
  afterEach(() => http.verify());

  function screen() { return route.routeNativeElement!; }

  function click(selector: string) {
    screen().querySelector<HTMLButtonElement>(selector)!.click();
    route.detectChanges();
  }

  async function navigateAfter(action: () => void) {
    const done = firstValueFrom(router.events.pipe(filter(event => event instanceof NavigationEnd)));
    action();
    await done;
    route.detectChanges();
  }

  function loadLead(linked = false) {
    http.expectOne(base + 'settings/lead-schema').flush(schema);
    http.expectOne(detail).flush(lead);
    http.expectOne(detail + '/activity?page=0&size=10').flush({...empty, items: linked ? [
      {id: 'start', eventType: 'CONVERSATION_INITIATED', actorLabel: 'Jamie', details: {conversationId: thread.id}}
    ] : []});
    route.detectChanges();
    http.expectOne(detail + '/tasks').flush([]);
    http.expectOne(detail + '/notes').flush([]);
    http.expectOne(detail + '/facebook-submissions').flush([]);
    http.expectOne(list + '&leadId=lead').flush(linked ? {...empty, total: 1, items: [
      {...thread, latestActivityAt: message.occurredAt, preview: message.body, status: 'OPEN'}
    ]} : empty);
    route.detectChanges();
  }

  function resolve(leadId = lead.id) {
    const request = http.expectOne(inbox + '/resolve');
    expect(request.request.body).toEqual(jasmine.objectContaining({leadId, contactId: contact.id, channel: 'WHATSAPP'}));
    request.flush({...resolution, recipient: {...recipient, leadId}});
    route.detectChanges();
  }

  function chooseTemplate() {
    const field = screen().querySelector<HTMLSelectElement>('dialog app-template-composer select:last-child option[value="follow_up|en"]')!.parentElement as HTMLSelectElement;
    field.value = template.name + '|' + template.language;
    field.dispatchEvent(new Event('change', {bubbles: true}));
    route.detectChanges();
    expect(screen().querySelector('dialog .preview')!.textContent).toContain(message.body);
  }

  async function send() {
    const button = screen().querySelector<HTMLButtonElement>('dialog .footer .btn-primary')!;
    button.click();
    button.click();
    const post = http.expectOne({url: inbox + '/initiate', method: 'POST'});
    expect(post.request.body).toEqual(jasmine.objectContaining({
      kind: 'TEMPLATE', templateName: template.name, language: template.language, normalizedPhone: contact.phone,
      templateVersion: template.templateVersion,
      connectionId: 'office', parameters: {first_name: 'Pat'}, requestId: post.request.headers.get('Idempotency-Key')
    }));
    await navigateAfter(() => post.flush({conversationId: thread.id, state: 'QUEUED', id: message.id}));
    expect(router.url).toBe('/inbox/selected');
    expect(screen().querySelector('dialog')).toBeNull();
  }

  function loadSelected() {
    // Even if the selected conversation falls outside the first list page,
    // it must stay visible once authorised by the thread endpoint.
    http.expectOne(list).flush(empty);
    http.expectOne(selected + '?page=0&size=50').flush({...thread, total: 1, size: 50, page: 0, messages: [message]});
    http.expectOne(selected + '/read').flush(null);
    route.detectChanges();
    http.expectOne(eligibility).flush({...rules, waitingForResponse: true});
    http.expectOne(detail).flush(lead);
    route.detectChanges();
    http.expectOne(detail + '/tasks').flush([]);
    http.expectOne(detail + '/notes').flush([]);
    route.detectChanges();
    expect(screen().querySelector('.conversation[aria-current=page]')!.textContent).toContain(contact.displayName);
    expect(screen().querySelector('.outbound')!.textContent).toContain(message.body);
    expect(screen().querySelector('.outbound')!.textContent).toContain('Queued');
    expect(screen().textContent).toContain('Waiting for customer response.');
  }

  it('starts a manual lead from its card, follows the exact queued thread and enables replies on inbound', async () => {
    await route.navigateByUrl('/leads/lead');
    loadLead();
    expect(screen().querySelector('#conversations')!.textContent).toContain('No conversations yet');
    click('#conversations .btn-primary');
    resolve();
    expect(screen().querySelector('dialog')!.textContent).toContain(contact.phone);
    expect(screen().querySelector('dialog textarea')).toBeNull();
    chooseTemplate();
    await send();
    loadSelected();
    const current = route.routeDebugElement!.componentInstance as InboxComponent;
    current.pollThread.next();
    http.expectOne(selected + '?page=0&size=50').flush({...thread, total: 2, size: 50, page: 0, messages: [
      {id: 'second', direction: 'INBOUND', body: 'Please call', occurredAt: '2025-01-02T10:30:00Z'},
      {...message, deliveryState: 'READ'}
    ]});
    http.expectOne(selected + '/read').flush(null);
    http.expectOne(eligibility).flush({...rules, windowOpen: true, freeFormAllowed: true});
    route.detectChanges();
    expect(screen().querySelector('textarea[aria-label="WhatsApp reply"]')).toBeTruthy();
    expect(screen().textContent).not.toContain('Waiting for customer response.');
    expect(screen().querySelector('.history')!.textContent).toContain('Please call');
    await route.navigateByUrl('/leads/lead');
    loadLead(true);
    const card = screen().querySelector('#conversations')!;
    expect(card.textContent).toContain(message.body);
    expect(card.textContent).toContain('Jamie');
    expect(card.textContent).toContain('Open conversation');
    expect(screen().querySelector('.timeline')!.textContent).toContain('Started a WhatsApp conversation');
  });

  it('lets either inbox action search, cancel, or start from a filtered empty view', async () => {
    await route.navigateByUrl('/inbox?view=UNASSIGNED&channel=WHATSAPP');
    http.expectOne(inbox + '?view=UNASSIGNED&page=0&size=25&channel=WHATSAPP').flush(empty);
    route.detectChanges();
    click('.welcome button');
    http.expectOne(search).flush(empty);
    route.detectChanges();
    click('dialog .footer .btn-outline-secondary');
    http.expectNone(inbox + '/initiate');
    click('header .btn-primary');
    http.expectOne(search).flush({...empty, items: [recipient], total: 1});
    route.detectChanges();
    click('dialog tbody button');
    resolve();
    chooseTemplate();
    await send();
    loadSelected();
    expect(screen().querySelector('nav a[aria-current]')!.textContent).toContain('Team');
  });

  it('requests only the selected contact and waits for a deliberate opportunity choice', async () => {
    const contacts = await route.navigateByUrl('/contacts', ContactsComponent);
    contacts.selection.next(contact);
    http.expectOne(base + 'contacts/pat/leads').flush([lead, {...lead, id: 'other', title: 'Other enquiry'}]);
    route.detectChanges();
    click('.card .btn-primary');
    http.expectOne(search + '&contactId=pat').flush({...empty, items: [recipient, {
      ...recipient, leadId: 'other', title: 'Other enquiry'
    }], total: 2});
    route.detectChanges();
    http.expectNone(inbox + '/resolve');
    click('dialog tbody tr:last-child button');
    resolve('other');
    chooseTemplate();
    await send();
    // The route now owns the selected conversation and performs a fresh authorised lookup.
    http.expectOne(list).flush(empty);
    http.expectOne(selected + '?page=0&size=50').flush({}, {status: 403, statusText: 'Forbidden'});
    route.detectChanges();
    expect(screen().querySelector('.conversation[aria-current]')).toBeNull();
    expect(screen().textContent).not.toContain(message.body);
  });

  it('saves once before opening the dialog, then retains the new lead when cancelled', async () => {
    const form = await route.navigateByUrl('/leads/new', CreateLeadComponent);
    http.expectOne(base + 'settings/lead-schema').flush(schema);
    form.form.patchValue({title: lead.title, serviceId: service.id});
    form.select(true, contact);
    http.expectOne(base + 'contacts/pat/leads?serviceId=service').flush([]);
    route.detectChanges();
    click('form > div:last-child button.btn-outline-primary');
    const save = http.expectOne({method: 'POST', url: base + 'leads'});
    expect(save.request.body.consent).toBeUndefined();
    http.expectNone(inbox + '/resolve');
    await navigateAfter(() => save.flush(lead));
    loadLead();
    resolve();
    click('dialog .footer .btn-outline-secondary');
    expect(router.url).toBe('/leads/lead');
    expect(screen().textContent).toContain('Lead created.');
    expect(screen().querySelector('dialog')).toBeNull();
    click('.actions .btn-outline-primary');
    resolve();
    click('dialog .footer .btn-outline-secondary');
    http.expectNone(request => request.method === 'DELETE' || request.url === inbox + '/initiate');
  });

  it('opens the row action with its own lead without another search', async () => {
    await route.navigateByUrl('/leads');
    http.expectOne(base + 'settings/lead-schema').flush(schema);
    http.expectOne(base + 'leads?page=0&size=25').flush({...empty, total: 1, items: [lead]});
    route.detectChanges();
    click('button[title="Start conversation"]');
    resolve();
    click('dialog .footer .btn-outline-secondary');
    expect(router.url).toBe('/leads');
  });
});
