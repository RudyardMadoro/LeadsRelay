import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { SessionService } from '../../core/authentication/session.service';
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
      provideRouter([{path: 'inbox', children: inboxRoutes}]),
      {provide: SessionService, useValue: {workspaceId: () => 'west', can: () => false}}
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
    const fixture = composer({...allowed, optedOut: true, freeFormAllowed: false, templateAllowed: false});
    const c = fixture.componentInstance;
    expect(fixture.nativeElement.textContent).toContain('opted out');
    c.fields.text.setValue('Hello');
    c.send();
    http.expectNone(endpoint + '/replies');
    c.evidence.controls.reason.setValue('Signed request');
    c.record();
    const consent = http.expectOne(endpoint + '/messaging-preferences');
    expect(consent.request.body).toEqual({preference: 'OPT_IN', scope: 'WHATSAPP_ALL', reason: 'Signed request'});
    consent.flush({});
    http.expectOne(endpoint + '/reply-eligibility?refreshTemplates=false').flush(allowed);
    expect(c.canSend()).toBeTrue();
  });
});
