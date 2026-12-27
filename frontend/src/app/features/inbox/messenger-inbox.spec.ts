import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { RemindersService } from '../reminders/reminders.service';
import { inboxRoutes } from './inbox.routes';
import { InboxUnread } from './inbox-unread.service';
import { ReplyComponent } from './reply.component';
import { ReplyEligibility } from './inbox.models';
import { LinkConversationComponent } from './link-conversation.component';

describe('Shared Messenger inbox', () => {
  const base = '/api/workspaces/west/inbox';
  const thread = base + '/thread';
  const policy = thread + '/reply-eligibility?refreshTemplates=false';
  const rules: ReplyEligibility = {sendingNumber: 'West Office', windowOpen: true,
    freeFormAllowed: true, templateAllowed: false, templates: [], optedOut: false, dispatchPaused: false, reasons: [],
    attachmentAllowed: true, maxAttachmentBytes: 1048576, attachmentTypes: ['image/png'], canRecordConsent: true};
  let http: HttpTestingController;
  const workspace = signal('west');
  beforeEach(() => {
    workspace.set('west');
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([{path: 'inbox', children: inboxRoutes}]),
      {provide: SessionService, useValue: {
        workspaceId: workspace, can: (grant: string) => grant === 'VIEW_SALES_DATA',
        membership: () => ({role: 'SALES_REPRESENTATIVE'}), invalidate: new Subject<void>()
      }},
      {provide: RemindersService, useValue: {refresh: jasmine.createSpy()}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('hides unread counts immediately on a workspace change and cancels the old request', () => {
    const counter = TestBed.runInInjectionContext(() => new InboxUnread());
    TestBed.tick();
    http.expectOne(base + '/unread').flush({unreadCount: 3});
    expect(counter.unread()).toBe(3);
    counter.refresh();
    TestBed.tick();
    const old = http.expectOne(base + '/unread');
    workspace.set('east');
    expect(counter.unread()).toBe(0);
    TestBed.tick();
    expect(old.cancelled).toBeTrue();
    http.expectOne('/api/workspaces/east/inbox/unread').flush({unreadCount: 1});
    expect(counter.unread()).toBe(1);
  });

  function composer(eligibility = rules) {
    const fixture = TestBed.createComponent(ReplyComponent);
    fixture.componentRef.setInput('id', 'thread');
    fixture.componentRef.setInput('messenger', true);
    fixture.detectChanges();
    http.expectOne(policy).flush(eligibility);
    fixture.detectChanges();
    return fixture;
  }

  it('filters by Page and displays scoped media, referrals and external replies in the same inbox', async () => {
    const route = await RouterTestingHarness.create('/inbox/thread?channel=FACEBOOK_MESSENGER&connectionId=west');
    const summary = {id: 'thread', connectionId: 'west', channel: 'FACEBOOK_MESSENGER', customer: 'Riley',
      receivingNumber: 'West Office', unread: true, unreadCount: 2};
    http.expectOne(base + '?view=TEAM&page=0&size=25&channel=FACEBOOK_MESSENGER&connectionId=west')
      .flush({items: [summary], total: 1, page: 0, size: 25, messengerPages: [{id: 'west', name: 'West Office'}]});
    route.detectChanges();
    const screen = route.routeNativeElement!;
    expect(screen.querySelector('.unread')?.textContent).toContain('2 new');
    expect(screen.querySelector('select')?.value).toBe('west');
    http.expectOne(thread + '?page=0&size=50').flush({...summary, page: 0, size: 50, total: 2, messages: [
      {id: 'two', direction: 'OUTBOUND', external: true, body: 'Hello', deliveryState: 'READ', occurredAt: '2026-10-01T09:05:00Z'},
      {id: 'one', direction: 'INBOUND', body: 'Hi', occurredAt: '2026-10-01T09:00:00Z', referral: {ad_id: 'advert'},
        attachments: [{attachmentId: 'document', mediaState: 'AVAILABLE', filename: 'quote.pdf', mediaType: 'application/pdf'},
          {attachmentId: 'pending', mediaState: 'RETRY_SCHEDULED', filename: 'image.png'}]}
    ]});
    http.expectOne(thread + '/read').flush(null);
    route.detectChanges();
    http.expectOne(policy).flush(rules);
    route.detectChanges();
    expect(screen.querySelector('.unread')).toBeNull();
    const history = screen.querySelector('.history')!;
    expect(history.textContent).toContain('Ad advert');
    expect(history.textContent).toContain('Sent outside LeadsRelay');
    expect(history.textContent).toContain('Read');
    expect(history.textContent).toContain('Retrieving image.png');
    expect(history.querySelector('a')?.getAttribute('href')).toBe('/api/workspaces/west/attachments/document');
    expect(screen.querySelector('app-reply')!.textContent).not.toContain('template');
    expect(screen.querySelector('[aria-label="Messenger reply"]')).not.toBeNull();

    // The inbox responds to its content area, independently of the app sidebar.
    const inbox = screen.querySelector('.inbox')!.parentElement!;
    const visible = (selector: string) => getComputedStyle(screen.querySelector(selector)!).display !== 'none';
    for (const width of [375, 820, 1280]) {
      inbox.style.width = width + 'px';
      expect(visible('.conversations')).withContext('list at ' + width).toBe(width > 685);
      expect(visible('app-thread .back')).withContext('back link at ' + width).toBe(width <= 685);
      expect(visible('app-thread aside')).withContext('lead panel at ' + width).toBe(width > 1000);
      expect(visible('app-thread article .context-toggle')).withContext('lead button at ' + width).toBe(width <= 1000);
    }
  });

  it('sends eligible emoji text only once, excludes provider identifiers and locks uncertain replies', () => {
    const c = composer().componentInstance;
    c.fields.text.setValue('😀'.repeat(2001));
    expect(c.canSend()).toBeFalse();
    c.fields.text.setValue('Hello 😀');
    c.send();
    c.send();
    const request = http.expectOne(thread + '/replies');
    expect(request.request.body).toEqual({kind: 'FREE_FORM', text: 'Hello 😀', requestId: jasmine.any(String),
      templateName: null, language: null, parameters: {}});
    request.flush({}, {status: 504, statusText: 'Lost reply'});
    expect(c.ambiguous()).toBeTrue();
    c.send();
    http.expectNone(thread + '/replies');
  });

  it('validates files and uploads one attachment with an idempotency key', () => {
    const c = composer().componentInstance;
    c.selectAttachment(new File(['bad'], 'file.html', {type:'text/html'}));
    expect(c.canSend()).toBeFalse();
    c.selectAttachment(new File(['file'], 'photo.png', {type: 'image/png'}));
    c.send();
    c.send();
    const upload = http.expectOne(thread + '/replies/attachment');
    expect(upload.request.headers.get('Idempotency-Key')).toBeTruthy();
    expect(upload.request.body.get('file').name).toBe('photo.png');
    upload.flush({state: 'QUEUED', correlationId: 'synthetic'});
    expect(c.attachment()).toBeNull();
  });

  it('blocks expired replies, refreshes eligibility and records Page-scoped opt-out evidence', () => {
    const expired = {...rules, windowOpen: false, freeFormAllowed: false, attachmentAllowed: false, reasons: ['Reply window expired']};
    const fixture = composer(expired);
    const c = fixture.componentInstance;
    expect(fixture.nativeElement.textContent).toContain('Reply window expired');
    c.fields.text.setValue('Hi');
    c.send();
    http.expectNone(thread + '/replies');
    c.check(true);
    http.expectOne(policy).flush(rules);
    expect(c.canSend()).toBeTrue();
    c.evidence()!.form.patchValue({preference: 'OPT_OUT', source: 'WRITTEN', evidenceAt: '2025-01-02T12:34', reason: 'Request'});
    c.record();
    const optOut = http.expectOne(thread + '/messaging-preferences');
    expect(optOut.request.body.scope).toBe('MESSENGER_ALL');
    optOut.flush({});
    http.expectOne(policy).flush({...rules, freeFormAllowed: false, optedOut: true});
    expect(c.canSend()).toBeFalse();
  });

  it('requires an open opportunity and a reason, preserving the expected lead across background updates', () => {
    const fixture = TestBed.createComponent(LinkConversationComponent);
    fixture.componentRef.setInput('thread', {id:'thread', leadId:'initial'});
    fixture.detectChanges();
    http.expectOne(base + '/recipients?search=&page=0&size=8').flush({items:[], total:0});
    const c = fixture.componentInstance;
    const lead = {leadId:'target', name:'Riley', contactId:'customer', hasConversation:true};
    c.choose({...lead, stage:'WON'});
    expect(c.target()).toBeNull();
    c.choose({...lead, stage:'NEW'});
    c.confirm();
    http.expectNone(thread + '/link');
    fixture.componentRef.setInput('thread', {id:'thread', leadId:'updated'});
    c.reason.setValue('Confirmed with the customer');
    c.confirm();
    const link = http.expectOne(thread + '/link');
    expect(link.request.body.expectedLeadId).toBe('initial');
    link.flush({}, {status:409, statusText:'Conflict'});
    expect(c.busy()).toBeFalse();
  });
});
