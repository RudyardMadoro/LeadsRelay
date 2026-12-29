import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { CreateLeadComponent } from '../leads/create-lead.component';
import { eventText } from '../leads/activity';
import { RemindersService } from '../reminders/reminders.service';
import { InboxComponent } from './inbox.component';
import { instagramMediaNotice, Message, ReplyEligibility } from './inbox.models';
import { inboxRoutes } from './inbox.routes';
import { ReplyComponent } from './reply.component';
import { InstagramThreadsComponent } from './instagram-threads.component';

describe('Instagram shared inbox', () => {
  const base = '/api/workspaces/west/';
  const list = base + 'inbox?view=TEAM&page=0&size=25';
  const thread = base + 'inbox/chat';
  const history = thread + '?page=0&size=50';
  const check = thread + '/reply-eligibility?refreshTemplates=false';
  const policy: ReplyEligibility = {windowOpen: true, freeFormAllowed: true, templateAllowed: false, templates: [],
    dispatchPaused: false, optedOut: false, reasons: [], canRecordConsent: true, sendingNumber: '@west',
    attachmentAllowed: true, attachmentTypes: ['image/png', 'video/mp4'], maxImageBytes: 10, maxAttachmentBytes: 100};
  const summary = {channel: 'INSTAGRAM', connectionId: 'office', id: 'chat', receivingNumber: '@west', stage: 'NEW',
    username: 'riley', owner: 'Alex', customer: 'Riley', unread: true, unreadCount: 3, linkState: 'LINKED'};
  const dm = {id: 'local', providerMessageId: 'mid', direction: 'INBOUND', contentType: 'TEXT', contentState: 'AVAILABLE',
    body: 'Is there an opening?', occurredAt: '2026-11-05T12:30:00Z', reaction: '❤️', editedAt: '2026-11-05T12:31:00Z'} as Message;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([{path: 'inbox', children: inboxRoutes}]),
      {provide: SessionService, useValue: {workspaceId: () => 'west', can: (grant: string) => grant === 'VIEW_SALES_DATA',
        membership: () => ({role: 'SALES_REPRESENTATIVE'}), invalidate: new Subject<void>()}},
      {provide: RemindersService, useValue: {refresh: jasmine.createSpy()}}
    ]});
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  function composer(rules = policy) {
    const fixture = TestBed.createComponent(ReplyComponent);
    fixture.componentRef.setInput('id', 'chat');
    fixture.componentRef.setInput('instagram', true);
    fixture.componentRef.setInput('messages', [dm]);
    fixture.detectChanges();
    http.expectOne(check).flush(rules);
    fixture.detectChanges();
    return fixture;
  }

  async function selected() {
    const route = await RouterTestingHarness.create('/inbox/chat?channel=INSTAGRAM&connectionId=office');
    http.expectOne(list + '&channel=INSTAGRAM&connectionId=office').flush({
      page: 0, size: 25, total: 1, items: [summary], instagramAccounts: [{id: 'office', name: '@west'}]
    });
    route.detectChanges();
    expect(route.routeNativeElement!.querySelector('.unread')?.textContent).toContain('3 new');
    return route;
  }

  it('filters by account, marks the selection read and renders only scoped files, states and supported context', async () => {
    const route = await selected();
    const attachments = ['image/png', 'video/mp4', 'audio/wav'].map((mediaType, i) => ({
      mediaState: 'AVAILABLE', attachmentId: 'file' + i, mediaType
    }));
    const messages = [
      {...dm, id: 'failed', providerMessageId: null, deliveryState: 'FAILED', direction: 'OUTBOUND',
        body: 'Follow up', failureReason: 'Message rejected', replyToProviderMessageId: 'mid'},
      {...dm, id: 'unsent', providerMessageId: 'removed', contentState: 'DELETED', body: 'Hidden message',
        attachments: [{mediaState: 'AVAILABLE', attachmentId: 'hidden-file'}]},
      {...dm, id: 'media', providerMessageId: 'media-mid', body: '', contentType: 'IMAGE',
        attachments: [...attachments, {mediaState: 'EXPIRED', mediaKind: 'STORY_MENTION'},
          {mediaState: 'RETRIEVAL_FAILED'}, {mediaState: 'UNSUPPORTED'}, {mediaState: 'UNAVAILABLE', mediaKind: 'IG_REEL'},
          {mediaState: 'PROCESSING'}]},
      {...dm, referral: {channel: 'INSTAGRAM', ad_id: 'advert', campaign_id: 'summer'}}
    ];
    http.expectOne(history).flush({...summary, page: 0, size: 50, total: messages.length, messages});
    http.expectOne(thread + '/read').flush(null);
    route.detectChanges();
    http.expectOne(check).flush(policy);
    route.detectChanges();
    const screen = route.routeNativeElement!;
    expect(screen.querySelector('select')?.value).toBe('office');
    expect(screen.querySelector('.unread')).toBeNull();
    const chat = screen.querySelector('.history')!;
    for (const snippet of ['@riley', '@west', 'Alex', 'Ad advert', 'Campaign summer', '❤️', 'Edited',
         'This message was unsent.', 'This Instagram story has expired.', 'This message type is not supported.',
         'This shared Instagram content is unavailable.', 'The media could not be retrieved.', 'Retrieving media…',
         'Message rejected', 'Reply to Is there an opening?', 'Review and retry']) {
      expect(screen.textContent).withContext(snippet).toContain(snippet);
    }
    expect(screen.textContent).not.toContain('Hidden message');
    expect(chat.querySelectorAll('a[download]').length).toBe(3);
    ['img','video','audio'].forEach((tag, i) => expect(chat.querySelector(tag)?.getAttribute('src')).toBe(base + 'attachments/file' + i));
    chat.querySelector('img')!.dispatchEvent(new Event('error'));
    route.detectChanges();
    expect(chat.querySelector('img')).toBeNull();
    expect(screen.querySelector('app-reply')!.textContent).not.toContain('template');
    expect(instagramMediaNotice({...dm, contentState: 'UNSUPPORTED', body: 'This message type is not supported.'},
      {mediaState: 'UNSUPPORTED'})).toBe('');
  });

  it('keeps the same history, internal notes and tasks when ownership changes and clears a revoked conversation', async () => {
    const route = await selected();
    const inbox = route.routeDebugElement!.componentInstance as InboxComponent;
    for (const owner of ['Alex', 'Jamie']) {
      if (owner !== 'Alex') inbox.pollThread.next();
      http.expectOne(history).flush({...summary, leadId: 'lead', owner, page: 0, size: 50, total: 1, messages: [dm]});
      if (owner === 'Alex') http.expectOne(thread + '/read').flush(null);
      route.detectChanges();
      http.expectOne(check).flush(policy);
      const lead = base + 'leads/lead';
      http.expectOne(lead).flush({id: 'lead', contact: {displayName: 'Riley'}, title: 'Installation', service: {name: 'Solar'},
        status: 'NEW', collaborators: [], primaryOwner: {displayName: owner}});
      route.detectChanges();
      http.expectOne(lead + '/tasks').flush([{id: 'task', title: 'Book a visit', status: 'OPEN', assigneeLabel: owner,
        dueAt: '2026-11-06T10:00:00Z', workspaceTimezone: 'UTC'}]);
      http.expectOne(lead + '/notes').flush([{id: 'note', body: 'Prior note', internal: true,
        authorLabel: 'Alex', createdAt: '2026-11-05T12:45:00Z'}]);
      route.detectChanges();
      const screen = route.routeNativeElement!;
      expect(screen.querySelector('article header')?.textContent).toContain(owner);
      for (const text of ['Book a visit', 'Prior note', dm.body, '@west']) expect(screen.textContent).toContain(text);
    }
    inbox.pollThread.next();
    http.expectOne(history).flush({}, {status: 403, statusText: 'Forbidden'});
    route.detectChanges();
    expect(route.routeNativeElement!.textContent).not.toContain(dm.body);
    expect(route.routeNativeElement!.textContent).not.toContain('Prior note');
  });

  it('enforces UTF-8 and character limits, queues one reply by local ID and clears the successful draft', () => {
    const fixture = composer();
    const c = fixture.componentInstance;
    c.fields.text.setValue('😀'.repeat(251));
    expect(c.canSend()).toBeFalse();
    c.fields.text.setValue('a'.repeat(1000));
    expect(c.canSend()).toBeFalse();
    c.fields.text.setValue('Yes 😀');
    c.quote(dm);
    c.send();
    c.send();
    const request = http.expectOne(thread + '/replies');
    expect(request.request.body).toEqual({requestId: jasmine.any(String), kind: 'FREE_FORM', text: 'Yes 😀',
      templateName: null, language: null, parameters: {}, replyToMessageId: 'local'});
    request.flush({state: 'QUEUED', correlationId: 'one'});
    expect(c.fields.text.value).toBe('');
    expect(c.target()).toBeUndefined();
    expect(c.notice()).toContain('queued');
  });

  it('supports attachment previews and removal, validates image size and sends a single quoted file', () => {
    const fixture = composer();
    const c = fixture.componentInstance;
    c.selectAttachment(new File(['01234567890'], 'big.png', {type: 'image/png'}));
    expect(c.canSend()).toBeFalse();
    const file = new File(['image'], 'ok.png', {type: 'image/png'});
    c.selectAttachment(file);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('img.preview')).toBeTruthy();
    const revoke = spyOn(URL, 'revokeObjectURL').and.callThrough();
    c.selectAttachment(null);
    expect(revoke).toHaveBeenCalled();
    c.selectAttachment(file);
    c.quote(dm);
    c.send();
    c.send();
    const request = http.expectOne(thread + '/replies/attachment');
    expect(request.request.headers.get('Idempotency-Key')).toBeTruthy();
    expect(request.request.body.get('file').name).toBe('ok.png');
    expect(request.request.body.get('replyToMessageId')).toBe('local');
    request.flush({state: 'ACCEPTED', correlationId: 'accepted'});
    expect(c.previewUrl()).toBe('');
  });

  it('disables expired replies and records account-scoped opt-outs', () => {
    const reason = 'The Instagram messaging window has expired.';
    const fixture = composer({...policy, freeFormAllowed: false, windowOpen: false, reasons: [reason]});
    expect(fixture.nativeElement.textContent).toContain(reason);
    expect(fixture.nativeElement.querySelector('button.btn-primary:disabled')).toBeTruthy();
    const c = fixture.componentInstance;
    c.fields.text.setValue('Hello');
    c.send();
    http.expectNone(thread + '/replies');
    c.check(true);
    http.expectOne(check).flush(policy);
    c.evidence()!.form.patchValue({preference: 'OPT_OUT', source: 'WRITTEN', evidenceAt: '2025-01-02T12:34', reason: 'Request'});
    c.record();
    const preference = http.expectOne(thread + '/messaging-preferences');
    expect(preference.request.body.scope).toBe('INSTAGRAM_ALL');
    preference.flush({});
    http.expectOne(check).flush({...policy, optedOut: true, freeFormAllowed: false});
    expect(c.canSend()).toBeFalse();
  });

  it('keeps confirmed failures editable and locks uncertain outcomes without automatically resending', () => {
    const c = composer().componentInstance;
    c.redraft({...dm, direction: 'OUTBOUND', deliveryState: 'FAILED'});
    expect(c.fields.text.value).toBe(dm.body);
    http.expectNone(thread + '/replies');
    c.send();
    http.expectOne(thread + '/replies').flush({state: 'UNCERTAIN', correlationId: 'two'});
    expect(c.ambiguous()).toBeTrue();
    c.redraft({...dm, direction: 'OUTBOUND', deliveryState: 'UNCERTAIN'});
    c.send();
    http.expectNone(thread + '/replies');
  });

  it('opens only existing threads for the selected contact or opportunity', async () => {
    const fixture = TestBed.createComponent(InstagramThreadsComponent);
    const c = fixture.componentInstance;
    fixture.componentRef.setInput('contactId', 'pat');
    c.expanded.set(true);
    fixture.detectChanges();
    TestBed.tick();
    http.expectOne(list + '&channel=INSTAGRAM&contactId=pat').flush({items: [], total: 0, page: 0, size: 25});
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Wait for the customer');
    fixture.componentRef.setInput('leadId', 'lead');
    fixture.detectChanges();
    TestBed.tick();
    http.expectOne(list + '&leadId=lead&channel=INSTAGRAM').flush({items: [summary], total: 1, page: 0, size: 25});
    await fixture.whenStable();
    fixture.detectChanges();
    const open = spyOn(c.openConversation, 'emit');
    fixture.nativeElement.querySelector('.btn-outline-primary').click();
    expect(open).toHaveBeenCalledWith('chat');
    http.expectNone(base + 'inbox/initiate');
  });

  it('keeps manually entered usernames separate from messaging consent and scoped identity', () => {
    const fixture = TestBed.createComponent(CreateLeadComponent);
    const form = fixture.componentInstance;
    http.expectOne(base + 'settings/lead-schema').flush({
      services:[{id: 'service', name: 'Solar', active: true}],fields:[],pipelines:[],defaultPipelineId:'sales'
    });
    form.form.patchValue({title: 'Quote', serviceId: 'service'});
    form.contact.patchValue({displayName: 'Riley', instagramUsername: '@riley'});
    fixture.detectChanges();
    form.save();
    const request = http.expectOne(base + 'leads');
    expect(request.request.body.contact.instagramUsername).toBe('riley');
    expect(request.request.body.consent).toBeUndefined();
    request.flush({}, {status: 409, statusText: 'Conflict'});
    http.expectNone(base + 'inbox/initiate');
    expect(eventText({eventType: 'OUTBOUND_MESSAGE_STATUS', details: {channel: 'INSTAGRAM', state: 'FAILED'}})).toBe('Instagram message · Failed');
  });
});
