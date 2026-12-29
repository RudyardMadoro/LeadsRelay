import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { fakeAsync, TestBed, tick } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/authentication/session.service';
import { ConsentFormComponent } from '../inbox/start/consent-form.component';
import { RemindersService } from '../reminders/reminders.service';
import { CreateLeadComponent } from './create-lead.component';
import { LeadDetailComponent } from './lead-detail.component';
import { stageIds, terminal } from './lead.models';
import { LeadsComponent } from './leads.component';
import { destinations, TransitionComponent } from './transition.component';

describe('Sales leads', () => {
  const base = '/api/workspaces/west/';
  const service = {id: 'support', name: 'Support', active: true};
  const schema = {services:[service, {id:'old',name:'Retired',active:false}],pipelines:[],fields:[],defaultPipelineId:'default'};
  const contact = {id: 'pat', displayName: 'Pat Sample', email: 'pat@example.test', phone: null, companyName: null};
  const lead = {
    id: 'assigned', title: 'Service enquiry', status: 'NEW', version: 7, service, contact, collaborators: [],
    intakeSource: 'META', intakeChannel: 'FACEBOOK_LEAD_ADS', createdAt: '2026-01-01T11:00:00Z'
  };
  let http: HttpTestingController;

  beforeEach(async () => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(),
      provideRouter([{path: 'leads', component: LeadsComponent}, {path: 'leads/:id', component: LeadDetailComponent}]),
      {provide: RemindersService, useValue: {refresh: jasmine.createSpy()}}
    ]});
    http = TestBed.inject(HttpTestingController);
    const session = TestBed.inject(SessionService).restore();
    http.expectOne('/api/auth/me').flush({
      user: {id: 'rep', displayName: 'New owner', email: 'rep@example.test'}, activeWorkspaceId: 'west',
      memberships: [{workspaceId: 'west', workspaceName: 'West', role: 'SALES_REPRESENTATIVE',
        status: 'ACTIVE', permissions: ['VIEW_SALES_DATA'], managedTeamCount: 0}]
    });
    await session;
  });
  afterEach(() => http.verify());

  describe('Representative lead list', () => {
    let harness: RouterTestingHarness;
    let list: LeadsComponent;
    beforeEach(async () => {
      harness = await RouterTestingHarness.create();
      list = await harness.navigateByUrl('/leads', LeadsComponent);
      http.expectOne(base + 'settings/lead-schema').flush(schema);
    });

    it('filters by Facebook Page, Instant Form and submission date and preserves filters on detail links', fakeAsync(() => {
      const initial = http.expectOne(base + 'leads?page=0&size=25');
      list.criteria.controls.intakeSource.setValue('FACEBOOK_LEAD_ADS');
      tick(300);
      expect(initial.cancelled).toBeTrue();
      http.expectOne(base + 'facebook/filters').flush({
        pages: [{id: 'provider-page', name: 'Test Page'}],
        forms: [{id: 'provider-form', name: 'Contact request', pageId: 'provider-page'}]
      });
      http.expectOne(base + 'leads?intakeSource=FACEBOOK_LEAD_ADS&page=0&size=25').flush({items: [], total: 0});
      harness.detectChanges();
      expect(harness.routeNativeElement!.textContent).toContain('Contact request');
      list.criteria.patchValue({pageId: 'provider-page', formId: 'provider-form', submittedFrom: '2026-01-01'});
      tick(300);
      const req = http.expectOne(r => r.url.startsWith(base + 'leads?'));
      const params = new URL(req.request.url, location.origin).searchParams;
      expect(params.get('intakeSource')).toBe('FACEBOOK_LEAD_ADS');
      expect(params.get('pageId')).toBe('provider-page');
      expect(params.get('formId')).toBe('provider-form');
      expect(params.get('submittedFrom')).toBe('2026-01-01');
      req.flush({items: [lead], total: 1, page: 0, size: 25});
      harness.detectChanges();
      const row = harness.routeNativeElement!.querySelector('tbody tr')!;
      expect(row.querySelector('.facebook-badge')!.textContent).toContain('Facebook Lead Ads');
      const link = row.querySelector('a')!;
      expect(link.textContent).toContain(lead.title);
      expect(link.href).toContain('/leads/assigned?');
      expect(link.href).toContain('formId=provider-form');
      list.criteria.controls.intakeSource.setValue('MANUAL');
      tick(300);
      http.expectOne(base + 'leads?intakeSource=MANUAL&page=0&size=25').flush({items: [], total: 0});
      harness.detectChanges();
      expect(harness.routeNativeElement!.querySelector('[formControlName="pageId"]')).toBeNull();
    }));
  });

  it('renders current values alongside original Facebook answers and readable activity descriptions', async () => {
    const harness = await RouterTestingHarness.create('/leads/assigned');
    http.expectOne(base + 'settings/lead-schema').flush(schema);
    const url = base + 'leads/assigned';
    http.expectOne(url).flush({...lead, estimatedBudget: 1250,
      customFields: [{id: 'field', label: 'Priority choices', type: 'MULTI_SELECT', value: ['Planning', 'Installation']}]});
    http.expectOne(url + '/activity?page=0&size=10').flush({page: 0, size: 10, total: 3, items: [
      {id: '3', eventType: 'LEAD_REOPENED', details: {newStage: 'PROPOSAL_SENT', reason: 'Client returned'}},
      {id: '2', eventType: 'FACEBOOK_FORM_SUBMITTED', details: {
        summary: 'Facebook Instant Form linked to existing lead: Contact request', campaign: 'Winter enquiries'}},
      {id: '1', eventType: 'FACEBOOK_FORM_SUBMITTED', details: {
        summary: 'Lead captured through Facebook Instant Form: First enquiry', campaign: 'Unknown'}}
    ]});
    harness.detectChanges();
    http.expectOne(url + '/tasks').flush([]);
    http.expectOne(url + '/notes').flush([]);
    http.expectOne(base + 'inbox?view=TEAM&page=0&size=25&leadId=assigned').flush({items: [], total: 0, size: 25});
    http.expectOne(url + '/facebook-submissions').flush([{
      formName: 'Contact request', externalLeadId: '90071992547409931234', receivedAt: lead.createdAt,
      questionLabels: {topics: 'Topics of interest'}, answers: {topics: ['Repairs', 'Consultation']}
    }]);
    harness.detectChanges();
    const detail = harness.routeNativeElement!;
    for (const label of ['Current lead fields', '1250', 'Priority choices', 'Planning · Installation']) {
      expect(detail.textContent).toContain(label);
    }
    const source = detail.querySelector('app-facebook-source')!.textContent;
    expect(source).toContain('Topics of interest');
    expect(source).toContain('Repairs · Consultation');
    const timeline = detail.querySelector('.timeline')!.textContent;
    expect(timeline).toContain('Reopened to Proposal Sent: Client returned');
    expect(timeline).toContain('Facebook Instant Form linked to existing lead: Contact request · Winter enquiries');
    expect(timeline).toContain('Lead captured through Facebook Instant Form: First enquiry');
    expect(timeline).not.toContain(' · Unknown');
  });

  function intake() {
    const fixture = TestBed.createComponent(CreateLeadComponent);
    http.expectOne(base + 'settings/lead-schema').flush(schema);
    fixture.detectChanges();
    fixture.componentInstance.form.patchValue({title: '  Service enquiry ', serviceId: service.id});
    fixture.componentInstance.contact.patchValue({displayName: ' Pat Sample ', email: contact.email});
    tick(300);
    http.expectOne(base + 'contacts/duplicates?email=pat%40example.test').flush([{...contact, matchReasons: ['Email']}]);
    fixture.detectChanges();
    return fixture;
  }

  it('checks duplicates and related opportunities before reusing a contact', fakeAsync(() => {
    const fixture = intake();
    const component = fixture.componentInstance;
    expect(fixture.nativeElement.textContent).not.toContain('Retired');
    expect(fixture.nativeElement.querySelector('button[type=submit]').disabled).toBeTrue();
    component.save();
    http.expectNone(base + 'leads');
    fixture.nativeElement.querySelector('section[aria-live] button').click();
    component.save();
    http.expectNone(base + 'leads');
    http.expectOne(base + 'contacts/pat/leads?serviceId=support').flush([lead]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('a[href="/leads/assigned"]').textContent).toContain(lead.title);
    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
    fixture.nativeElement.querySelector('button[type=submit]').click();
    const request = http.expectOne({method: 'POST', url: base + 'leads'});
    expect(request.request.body).toEqual(jasmine.objectContaining({title: lead.title, contactId: 'pat', contact: null}));
    request.flush({id: 'new'});
    expect(navigate).toHaveBeenCalledWith(['/leads', 'new'], {replaceUrl: true, info: 'created'});
  }));

  it('reuses an idempotency key only for unchanged retries after reviewing duplicate contacts', fakeAsync(() => {
    const component = intake().componentInstance;
    component.reviewed.setValue(true);
    component.save();
    component.save();
    const first = http.expectOne({method: 'POST', url: base + 'leads'});
    expect(first.request.body.contactId).toBeNull();
    expect(first.request.body.contact).toEqual({
      displayName: contact.displayName, email: contact.email, companyName: null, phone: null
    });
    const key = first.request.headers.get('Idempotency-Key');
    expect(key).toBeTruthy();
    first.error(new ProgressEvent('error'));
    component.save();
    const retry = http.expectOne(base + 'leads');
    expect(retry.request.headers.get('Idempotency-Key')).toBe(key);
    retry.error(new ProgressEvent('error'));
    component.form.controls.title.setValue('Different enquiry');
    component.save();
    const edited = http.expectOne(base + 'leads');
    expect(edited.request.headers.get('Idempotency-Key')).not.toBe(key);
    edited.error(new ProgressEvent('error'));
  }));

  it('binds explicit permission to the reviewed number and clears it if the recipient changes', fakeAsync(() => {
    const fixture = intake();
    const component = fixture.componentInstance;
    const phone = '+27641727623';
    component.select(true, {...contact, phone});
    http.expectOne(base + 'contacts/pat/leads?serviceId=support').flush([]);
    fixture.detectChanges();
    const consent = fixture.debugElement.query(By.directive(ConsentFormComponent)).componentInstance as ConsentFormComponent;
    expect(consent.value()).toBeNull();
    consent.form.patchValue({preference: 'OPT_IN', scope: 'WHATSAPP_UTILITY', source: 'TELEPHONE',
      evidenceAt: '2020-05-01T12:34', reason: 'Call record 47'});
    http.expectOne(base + 'inbox/countries').flush(['ZA']);
    component.save();
    const post = http.expectOne(base + 'leads');
    expect(post.request.body.consent).toEqual(jasmine.objectContaining({
      phone, preference: 'OPT_IN', scope: 'WHATSAPP_UTILITY', source: 'TELEPHONE', reason: 'Call record 47'
    }));
    post.error(new ProgressEvent('error'));
    component.select(false);
    expect(consent.value()).toBeNull();
    tick(300);
    http.expectOne(base + 'contacts/duplicates?email=pat%40example.test').flush([]);
  }));

  it('defines all stages and offers only reopening for terminal outcomes', () => {
    expect(stageIds).toEqual(['NEW', 'CONTACTED', 'QUALIFIED', 'PROPOSAL_SENT', 'WON', 'LOST']);
    expect(stageIds.filter(terminal)).toEqual(['WON', 'LOST']);
    expect(destinations('QUALIFIED')).toEqual(['CONTACTED', 'PROPOSAL_SENT', 'WON', 'LOST']);
    for (const outcome of ['WON', 'LOST']) expect(destinations(outcome)).toEqual(['REOPEN']);
  });

  function transition(status: string, target = '') {
    const fixture = TestBed.createComponent(TransitionComponent);
    fixture.componentRef.setInput('lead', {...lead, status});
    fixture.componentRef.setInput('target', target);
    fixture.detectChanges();
    return fixture;
  }

  it('requires qualification, submits one versioned stage change and blocks retries on conflict', () => {
    const fixture = transition('CONTACTED', 'QUALIFIED');
    const component = fixture.componentInstance;
    component.submit();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Enter a qualification summary');
    component.form.controls.qualification.setValue('  Confirmed budget ');
    component.submit();
    component.submit();
    const request = http.expectOne({method: 'POST', url: base + 'leads/assigned/stage'});
    expect(request.request.body).toEqual({stage: 'QUALIFIED', qualificationSummary: 'Confirmed budget', version: 7});
    request.flush({}, {status: 409, statusText: 'Conflict'});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Refresh lead');
    component.submit();
    http.expectNone(base + 'leads/assigned/stage');
  });

  for (const action of ['won', 'lost', 'reopen']) {
    it('validates and sends the versioned ' + action + ' decision', () => {
      const fixture = action === 'reopen' ? transition('LOST') : transition('PROPOSAL_SENT', action.toUpperCase());
      const component = fixture.componentInstance;
      const saved = jasmine.createSpy();
      component.saved.subscribe(saved);
      const url = base + 'leads/assigned/' + action;
      component.submit();
      http.expectNone(url);
      component.form.patchValue({qualification: '  Signed ', reason: ' Client request '});
      component.submit();
      const request = http.expectOne({method: 'POST', url});
      expect(request.request.body).toEqual(action === 'won'
        ? {version: 7, qualificationSummary: 'Signed'} : {version: 7, reason: 'Client request'});
      const result = {...lead, version: 8, status: action === 'reopen' ? 'PROPOSAL_SENT' : action.toUpperCase()};
      request.flush(result);
      expect(saved).toHaveBeenCalledOnceWith(result);
    });
  }
});
