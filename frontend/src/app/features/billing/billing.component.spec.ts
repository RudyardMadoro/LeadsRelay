import { signal } from '@angular/core';
import { RemindersService } from '../reminders/reminders.service';
import { InboxUnread } from '../inbox/inbox-unread.service';
import { TestBed, fakeAsync, flushMicrotasks, discardPeriodicTasks } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { BillingComponent } from './billing.component';
import { PlatformBillingComponent } from './platform-billing.component';
import { FeatureGateComponent } from './feature-gate.component';
import { SubscriptionStore } from './subscription.store';
import { SessionService } from '../../core/authentication/session.service';
import { allowed } from '../../core/permissions/navigation';
import { permissionGuard } from '../../core/guards/access';

describe('Subscription management',()=>{
  const url='/api/workspaces/w/billing';
  const platform='/api/platform/billing/';
  const s={workspace_id:'w',cycle:'MONTHLY',currency:'USD',status:'SUSPENDED',held:false,terms:{name:'Sales'},price:19,revision:2};
  const plan={code:'PRO',id:'pro',terms:{name:'Professional',marketing:'Automate',features:['CSV_EXPORT'],featured:true,
    prices:{USD:{MONTHLY:49,ANNUAL:490}},limits:{USERS:15,LEADS:5000,CHANNELS:5}}};
  const invoice={number:'LR-10',id:'invoice',balance:19,total:19,currency:'USD',status:'OPEN',description:'Sales',issued:'2026-01-01',due:'2026-02-01',subtotal:19,tax:0,credit:0,discount:0,paid:0,kind:'RENEWAL'};
  const data={subscription:s,plans:[plan],features:{COMMISSION_REPORTING:0},profile:{currency:'USD'},usage:{LEADS:{limit:100,remaining:20,used:80,percent:80}},
    methods:['Cash'],currencies:['USD'],payments:[],invoices:[invoice],notifications:[],blocked:[]};
  const member={role:'WORKSPACE_ADMIN',status:'ACTIVE',permissions:['VIEW_SALES_DATA'],workspaceId:'w',workspaceName:'Business',managedTeamCount:0,
    billing:{status:'SUSPENDED',held:false,plan:'Sales',features:{COMMISSION_REPORTING:0}}};
  let http:HttpTestingController;
  beforeEach(()=>{
    TestBed.configureTestingModule({imports:[BillingComponent,PlatformBillingComponent],providers:[
      SubscriptionStore,provideHttpClient(),provideHttpClientTesting(),provideRouter([]),
      {provide:SessionService,useValue:{workspaceId:()=> 'w',membership:()=>member,updateBilling:()=>undefined}},
      {provide:ActivatedRoute,useValue:{snapshot:{queryParamMap:convertToParamMap({})}}}
    ]});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>http.verify());
  function render(){
    const f=TestBed.createComponent(BillingComponent);
    http.expectOne(url).flush(data);flushMicrotasks();f.detectChanges();
    return f;
  }
  it('pauses header reads and clears counters until the business recovers', () => {
    const current = signal(member);
    Object.assign(TestBed.inject(SessionService), {membership: current, can: () => true});
    const inbox = TestBed.runInInjectionContext(() => new InboxUnread());
    const reminders = TestBed.runInInjectionContext(() => new RemindersService());
    TestBed.tick();
    http.expectNone('/api/workspaces/w/inbox/unread');
    http.expectNone('/api/workspaces/w/reminders');
    current.set({...member, billing: {...member.billing, status: 'ACTIVE'}});
    TestBed.tick();
    http.expectOne('/api/workspaces/w/inbox/unread').flush({unreadCount: 5});
    http.expectOne('/api/workspaces/w/reminders').flush([{readAt: null}]);
    expect(inbox.unread()).toBe(5);
    expect(reminders.unread()).toBe(1);
    current.set(member);
    expect(inbox.unread()).toBe(0);
    expect(reminders.unread()).toBe(0);
    TestBed.tick();
  });
  it('shows feature-specific guidance when a flag is disabled',()=>{
    const f=TestBed.createComponent(FeatureGateComponent);
    f.componentRef.setInput('label','Commission reporting');
    f.componentRef.setInput('feature','COMMISSION_REPORTING');
    f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Commission reporting is unavailable');
    expect(f.nativeElement.querySelector('a').getAttribute('href')).toContain('/billing?feature=COMMISSION_REPORTING');
  });
  it('suggests plans from live limits only when they have room',fakeAsync(()=>{
    Object.assign(TestBed.inject(ActivatedRoute).snapshot,{queryParamMap:convertToParamMap({feature:'LEADS'})});
    const f=render();
    expect(f.componentInstance.recommendations).toEqual(['Professional']);
    expect(f.nativeElement.textContent).toContain('Professional may meet this requirement');
  }));
  it('shows current use and switches to configured annual prices before confirmation',fakeAsync(()=>{
    const f=render();
    expect(f.nativeElement.querySelector('progress').value).toBe(80);
    expect(f.nativeElement.textContent).toContain('20 remaining');
    const page=f.componentInstance;
    page.tab='Plans';f.detectChanges();
    expect(f.nativeElement.textContent).toContain('USD 49');
    page.annual=true;f.detectChanges();expect(f.nativeElement.textContent).toContain('USD 490');
    void page.choose(plan);
    const req=http.expectOne(url+'/changes/preview');
    expect(req.request.body.cycle).toBe('ANNUAL');
    req.flush({name:'Professional',cycle:'ANNUAL',total:490,scheduled:true,excess:{USERS:3},lost:['CSV_EXPORT']});
    flushMicrotasks();f.detectChanges();
    expect(f.nativeElement.querySelector('dialog').textContent).toContain('over limit by 3');
    http.expectNone(url+'/changes');
  }));
  it('scopes invoice downloads and submits evidence without approving payment',fakeAsync(()=>{
    const f=render(), page=f.componentInstance;
    page.tab='Invoices';f.detectChanges();
    expect(f.nativeElement.querySelector('a').getAttribute('href')).toBe(url+'/invoices/invoice/pdf');
    page.open(invoice);page.reference='reference1';page.proof=new File(['test'],'sample.pdf');
    page.submit(invoice);
    const req=http.expectOne(url+'/manual-payments');
    expect(req.request.body.get('reference')).toBe('reference1');
    expect(req.request.body.has('proof')).toBeTrue();
    expect(req.request.body.has('status')).toBeFalse();
    req.flush({status:'PENDING'});flushMicrotasks();http.expectOne(url).flush(data);flushMicrotasks();
    expect(page.notice()).toContain('submitted for review');
  }));
  it('keeps billing reachable during suspension and separates role denials',fakeAsync(()=>{
    expect(allowed({...member,role:'SALES_MANAGER'},'billing')).toBeFalse();
    const guard=(path:string,access:string)=>TestBed.runInInjectionContext(()=>permissionGuard({data:{access},routeConfig:{path}} as any,{} as any));
    expect(guard('billing','billing')).toBeTrue();
    expect(String(guard('leads','VIEW_SALES_DATA'))).toBe('/billing');
    expect(String(guard('users','MANAGE_USERS'))).toBe('/denied');
    expect(TestBed.inject(SubscriptionStore).banner()).toContain('paused');
    discardPeriodicTasks();
  },{flush:false}));
  it('publishes a new version without changing the catalogue response',fakeAsync(()=>{
    const f=TestBed.createComponent(PlatformBillingComponent), page=f.componentInstance;
    http.expectOne(platform+'analytics').flush({});flushMicrotasks();
    page.switchTab('Plans');
    const catalog={settings:{config:{methods:[],currencies:['USD'],reminders:[],thresholds:[]}},features:[],
      plans:[{code:'PRO',revision:1}],versions:[plan]};
    http.expectOne(platform+'catalog').flush(catalog);flushMicrotasks();
    page.edit(catalog.plans[0]);page.terms.name='Revised';page.reason='Pricing review';page.publish('PUBLISH');
    const req=http.expectOne(platform+'plans');
    expect(req.request.body.terms.name).toBe('Revised');expect(plan.terms.name).toBe('Professional');
    req.flush(null);flushMicrotasks();http.expectOne(platform+'catalog').flush(catalog);flushMicrotasks();
  }));
  const gateway={enabled:true,environment:'TEST',currency:'ZAR',setupAmount:1,terms:'v1',automatic:true,collections:true,
    methods:[{id:'m',brand:'Visa',last_four:'4242',expiry:'2031-03-31',is_default:true,expired:false,terms_version:'v1',consent_at:'2026-01-01'}]};
  const online={...data,gateway,invoices:[{...invoice,currency:'ZAR'}],
    payments:[{id:'p',environment:'TEST',reference:'LR-123',invoice_id:'invoice',kind:'CHECKOUT',status:'FAILED',method:'Card',amount:19}]};
  it('requires consent and sends only terms with one idempotency key',fakeAsync(()=>{
    const f=TestBed.createComponent(BillingComponent),page=f.componentInstance;
    http.expectOne(url).flush(online);flushMicrotasks();
    const item=online.invoices[0];page.open(item);f.detectChanges();
    void page.secure(item);http.expectNone(url+'/invoices/invoice/pay');
    page.accepted=true;void page.secure(item);void page.secure(item);
    const req=http.expectOne(url+'/invoices/invoice/pay');
    expect(req.request.body).toEqual({accepted:true,terms:'v1'});
    expect(req.request.headers.has('Idempotency-Key')).toBeTrue();
    req.flush({id:'p'});flushMicrotasks();
    http.expectOne(url+'/payments/p/verify').flush({status:'PENDING'});flushMicrotasks();
    http.expectOne(url).flush(online);flushMicrotasks();f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Payment pending');
  }));
  for(const status of ['FAILED','CANCELLED','APPROVED'])it('uses verified '+status+' on a browser return',fakeAsync(()=>{
    Object.assign(TestBed.inject(ActivatedRoute).snapshot,{queryParamMap:convertToParamMap({reference:'LR-123',status:'success'})});
    const f=TestBed.createComponent(BillingComponent),page=f.componentInstance;
    http.expectOne(url).flush(online);flushMicrotasks();
    expect(page.result).toBe('');
    http.expectOne(url+'/payments/p/verify').flush({status});flushMicrotasks();
    http.expectOne(url).flush(online);flushMicrotasks();f.detectChanges();
    expect(page.result).toBe(status);expect(page.tab).toBe('Payments');
    expect(f.nativeElement.textContent).toContain('Pay now');
    page.paymentSearch='unknown';expect(page.paymentRows.length).toBe(0);
  }));
  it('displays masked cards and disables automatic collections',fakeAsync(()=>{
    const f=TestBed.createComponent(BillingComponent),page=f.componentInstance;
    http.expectOne(url).flush(online);flushMicrotasks();page.tab='Payment methods';f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Visa •••• 4242');
    page.cardAction={action:'Disable',id:''};page.confirmCard();
    const req=http.expectOne(url+'/auto-renewal');
    expect(req.request.body.accepted).toBeFalse();req.flush(null);flushMicrotasks();http.expectOne(url).flush(online);flushMicrotasks();
  }));
  it('renders separate collection metrics and submits a confirmed refund',fakeAsync(()=>{
    const f=TestBed.createComponent(PlatformBillingComponent),page=f.componentInstance;
    http.expectOne(platform+'analytics').flush({});flushMicrotasks();page.switchTab('Payments and collections');
    function refresh(){
      http.expectOne(platform+'collections/summary').flush({cash:{collected:19},portfolio:{},charts:{daily:[]},environment:'TEST',currency:'ZAR'});
      flushMicrotasks();http.expectOne(r=>r.url===platform+'collections/transactions').flush([{id:'p',amount:19,refunded:0,status:'APPROVED'}]);flushMicrotasks();
    }
    refresh();f.detectChanges();expect(f.nativeElement.textContent).toContain('Subscription cash');
    page.review('Refund',page.rows[0]);page.amount='5.00';page.reason='Return';page.financialAction();
    const req=http.expectOne(platform+'collections/transactions/p/refunds');expect(req.request.body.confirmed).toBeTrue();
    req.flush({status:'PROCESSING'});flushMicrotasks();refresh();
  }));
  for(const action of ['APPROVED','REJECTED']) it('sends a reason for '+action,fakeAsync(()=>{
    const page=TestBed.createComponent(PlatformBillingComponent).componentInstance;
    http.expectOne(platform+'analytics').flush({});flushMicrotasks();
    page.tab='Payments';page.selected={workspace_id:'w',id:'p'};page.reason='Bank review';page.manage(action);
    const req=http.expectOne(platform+'w/payments/p');
    expect(req.request.body.action).toBe(action);expect(req.request.body.reason).toBe('Bank review');
    req.flush(null);flushMicrotasks();http.expectOne(r=>r.url===platform+'payments').flush([]);flushMicrotasks();
  }));
});
