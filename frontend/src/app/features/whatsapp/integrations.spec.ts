import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { Failure, Health, Review } from './integration-api.service';
import { ReviewsComponent } from './reviews.component';
import { canReplay, WebhooksComponent } from './webhooks.component';
import { WhatsAppComponent } from './whatsapp.component';

describe('WhatsApp integration management', () => {
  const base = '/api/workspaces/west/integrations/';
  let http: HttpTestingController;
  let admin: boolean;
  let manager: boolean;

  beforeEach(() => {
    admin = false;
    manager = false;
    TestBed.configureTestingModule({providers: [
      provideHttpClient(), provideHttpClientTesting(), provideRouter([]),
      {provide: SessionService, useValue: {
        workspaceId: () => 'west', admin: () => admin,
        can: (grant: string) => manager && grant === 'MANAGE_SALES'
      }}
    ]});
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('offers replay only for the Messenger capability when Lead Ads shares the same Page ID', async () => {
    const fixture = TestBed.createComponent(WebhooksComponent);
    fixture.detectChanges();
    TestBed.tick();
    const shared = {assetId: 'office-page', enabled: true, name: 'Office'};
    http.expectOne(base + 'health').flush([{...shared, id:'forms', channel:'FACEBOOK_LEAD_ADS'},
      {...shared, id:'chat', channel:'FACEBOOK_MESSENGER'}]);
    const failure = {assetId:'office-page', state: 'QUARANTINED', attemptCount: 5};
    http.expectOne(base + 'failures').flush([{...failure, id:'a', connectionId:'forms'},
      {...failure, id:'b', connectionId:'chat'}, {...failure, id:'c'}]);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.data.value()!.map(row => row.replayable)).toEqual([false, true, false]);
  });

  it('does not fetch restricted health information for an administrator without management access', () => {
    admin = true;
    const fixture = TestBed.createComponent(WhatsAppComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.open('new');
    fixture.detectChanges();
    c.asset.patchValue({wabaId: 'account', phoneNumberId: 'line'});
    const token = fixture.nativeElement.querySelector('input[type=password]') as HTMLInputElement;
    token.value = 'test-only';
    c.save(token);
    expect(token.value).toBe('');
    const connect = http.expectOne(base + 'whatsapp');
    expect(connect.request.body).toEqual({
      wabaId: 'account', phoneNumberId: 'line', accessToken: 'test-only', environment: 'SANDBOX', productionApproved: false
    });
    connect.flush({error: {message: 'test-only'}}, {status: 400, statusText: 'Rejected'});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('test-only');
    http.expectNone(base + 'health');
  });

  it('allows a sales manager to monitor numbers without exposing connection actions', async () => {
    manager = true;
    const fixture = TestBed.createComponent(WhatsAppComponent);
    fixture.detectChanges();
    TestBed.tick();
    http.expectOne(base + 'health').flush([{id: 'one', channel: 'WHATSAPP_CLOUD', name: 'Sales', verificationState: 'VERIFIED'}]);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Sales');
    expect(fixture.nativeElement.textContent).not.toContain('Connect number');
    expect(fixture.nativeElement.textContent).not.toContain('Reconnect');
  });

  it('requires a matching candidate and sends a versioned resolution only once', async () => {
    manager = true;
    const item: Review = {
      id: 'review', state: 'PENDING', reviewType: 'POSSIBLE_CONTACT_MATCH', reason: 'Check identity', version: 7,
      contact: 'Sam', contactId: 'sam', message: 'Incoming message', occurredAt: '2026-05-06T10:00:00Z',
      candidates: [{contact: 'Sam', contactId: 'sam', leadId: 'lead', title: 'Fibre',
        owner: 'Chris', lastActivity: '2026-05-06T10:00:00Z'}]
    };
    const fixture = TestBed.createComponent(ReviewsComponent);
    fixture.detectChanges();
    TestBed.tick();
    http.expectOne(base + 'reviews').flush([item]);
    await fixture.whenStable();
    fixture.detectChanges();
    const c = fixture.componentInstance;
    c.open(item);
    c.form.patchValue({choice: 'unknown', reason: 'Customer confirmed'});
    c.resolve();
    http.expectNone(base + 'reviews/review/resolve');
    c.form.patchValue({choice: 'lead'});
    c.resolve();
    c.resolve();
    const request = http.expectOne(base + 'reviews/review/resolve');
    expect(request.request.body).toEqual({action: 'LINK_EXISTING', leadId: 'lead', version: 7, reason: 'Customer confirmed'});
    request.flush({error: {message: 'Review changed'}}, {status: 409, statusText: 'Conflict'});
    expect(c.error()).toBe('Review changed');
  });

  it('limits generic replay to quarantined events for unambiguous enabled assets', () => {
    const incident: Failure = {id: 'failure', assetId: 'asset', state: 'QUARANTINED', attemptCount: 5, createdAt: ''};
    const connection: Health = {
      id: 'one', assetId: 'asset', channel: 'WHATSAPP_CLOUD', enabled: true, name: 'Line',
      environment: 'SANDBOX', verificationState: 'VERIFIED', testReady: true, productionReady: false,
      webhookSubscribed: true, retryCount: 0, quarantineCount: 1
    };
    expect(canReplay(incident, [connection])).toBeTrue();
    expect(canReplay(incident, [{...connection, channel: 'FACEBOOK_LEAD_ADS'}])).toBeFalse();
    expect(canReplay({...incident, state: 'RETRY_SCHEDULED'}, [connection])).toBeFalse();
    expect(canReplay(incident, [connection, connection])).toBeFalse();
    expect(canReplay(incident, [{...connection, enabled: false}])).toBeFalse();
  });
});
