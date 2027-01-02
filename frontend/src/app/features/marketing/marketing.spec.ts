import { TestBed, fakeAsync, flushMicrotasks } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { HomeComponent } from './home.component';
import { PricingComponent } from './pricing.component';
import { EnquiryComponent } from './enquiry.component';
import { MarketingLayoutComponent } from './marketing-layout.component';
import { FaqComponent } from './faq.component';
import { VisitorService } from './visitor.service';
import { WizardComponent } from '../onboarding/wizard.component';
import { SessionService } from '../../core/authentication/session.service';
import { publicPages } from './product';

describe('Public website',()=>{
  let http:HttpTestingController;
  const snapshot={routeConfig:{path:''},queryParamMap:convertToParamMap({})};
  const plan={code:'SMALL',version:5,name:'Small team',features:['SHARED_INBOX'],limits:{USERS:3,LEADS:400,CHANNELS:1},
    prices:{USD:{monthly:25,annual:300,saving:0},ZAR:{monthly:520,annual:6000,saving:240}}};
  const response={plans:[plan],currencies:['USD','ZAR'],trialDays:0};
  beforeEach(()=>{
    localStorage.removeItem('lr.preferences.1');sessionStorage.removeItem('lr.campaign');
    snapshot.routeConfig.path='';snapshot.queryParamMap=convertToParamMap({});
    TestBed.configureTestingModule({providers:[provideRouter([]),provideHttpClient(),provideHttpClientTesting(),
      {provide:ActivatedRoute,useValue:{snapshot}}]});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>{
    http.verify();localStorage.removeItem('lr.preferences.1');sessionStorage.removeItem('lr.campaign');
  });
  it('renders the demo without authenticated requests and supports keyboard tab movement',()=>{
    const fixture=TestBed.createComponent(HomeComponent);
    fixture.detectChanges();
    const el=fixture.nativeElement as HTMLElement;
    expect(el.querySelector('h1')?.textContent).toContain('Easy handovers.');
    expect(el.querySelector('.hero a')?.getAttribute('href')).toBe('/register');
    el.querySelectorAll<HTMLButtonElement>('.hero .threads button')[1].click();fixture.detectChanges();
    expect(el.querySelector('.hero .thread')?.textContent).toContain('Sipho');
    el.querySelector('[role=tablist]')!.dispatchEvent(new KeyboardEvent('keydown',{key:'End'}));
    fixture.detectChanges();
    expect(el.querySelector('[aria-selected=true]')?.textContent).toBe('Analytics');
    expect(el.querySelector('[role=tabpanel]')?.textContent).toContain('Leads by channel');
  });
  it('keeps offers and sensitive routes out of the public page manifest',()=>{
    const paths=publicPages.map(p=>p.path);
    expect(new Set(paths).size).toBe(paths.length);
    expect(paths).not.toContain('billing');expect(paths).not.toContain('verify');expect(paths).not.toContain('platform');
  });
  it('supports dropdown Escape, a modal drawer and signed-in actions',fakeAsync(()=>{
    const fixture=TestBed.createComponent(MarketingLayoutComponent);fixture.detectChanges();
    const el=fixture.nativeElement as HTMLElement;
    const trigger=el.querySelector<HTMLButtonElement>('.lr-menu button')!;
    trigger.click();fixture.detectChanges();expect(trigger.getAttribute('aria-expanded')).toBe('true');
    document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));fixture.detectChanges();
    expect(el.querySelector('.flyout')).toBeNull();
    el.querySelector<HTMLButtonElement>('.mobile')!.click();expect(el.querySelector('dialog')?.open).toBeTrue();
    el.querySelector('dialog')!.close();
    void TestBed.inject(SessionService).restore();
    http.expectOne('/api/auth/me').flush({user:{id:'local'},memberships:[]});flushMicrotasks();
    fixture.detectChanges();expect(el.querySelector('header')?.textContent).toContain('Open Dashboard');
  }));
  it('expands FAQ answers with native controls',()=>{
    const fixture=TestBed.createComponent(FaqComponent);fixture.detectChanges();
    fixture.nativeElement.querySelector('summary').click();
    expect(fixture.nativeElement.querySelector('details').open).toBeTrue();
  });
  it('uses catalogue intervals and savings and preserves a currency-specific choice',()=>{
    const fixture=TestBed.createComponent(PricingComponent);
    http.expectOne('/api/public/pricing').flush(response);fixture.detectChanges();
    const el=fixture.nativeElement as HTMLElement;
    expect(el.querySelector('article strong')?.textContent).toContain('25');
    el.querySelectorAll<HTMLButtonElement>('button')[1].click();fixture.detectChanges();
    expect(el.querySelector('article strong')?.textContent).toContain('300');
    expect(el.querySelector('.saving')).toBeNull();
    const select=el.querySelector('select')!;select.value='ZAR';select.dispatchEvent(new Event('change'));fixture.detectChanges();
    expect(el.querySelector('.saving')?.textContent).toContain('240');
    const link=el.querySelector('article a')!.getAttribute('href')!;
    expect(link).toContain('currency=ZAR');expect(link).toContain('cycle=ANNUAL');
    expect(link).toContain('version=5');expect(link).not.toContain('6000');
  });
  it('does not advertise unlimited routing or custom pipelines without the entitlement',()=>{
    const fixture=TestBed.createComponent(PricingComponent);
    const limits={...plan.limits,PIPELINES:-1,RULES:-1};
    const upgraded={...plan,limits,code:'LARGE',features:['CUSTOM_PIPELINES','AUTOMATIC_ROUTING']};
    http.expectOne('/api/public/pricing').flush({...response,plans:[{...plan,limits},upgraded]});fixture.detectChanges();
    const rows=fixture.nativeElement.querySelectorAll('tbody tr');
    expect(rows[3].cells[1].textContent).toBe('Default only');
    expect(rows[4].cells[1].textContent).toBe('Not included');
    expect(rows[4].cells[2].textContent).toBe('Unlimited');
  });
  it('retries catalogue failures without inventing a price',()=>{
    const fixture=TestBed.createComponent(PricingComponent);
    http.expectOne('/api/public/pricing').flush(null,{status:503,statusText:'Unavailable'});fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('article')).toBeNull();
    fixture.nativeElement.querySelector('button').click();
    http.expectOne('/api/public/pricing').flush({...response,plans:[]});fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('no public plans');
  });
  it('carries a selection into the existing registration request',fakeAsync(()=>{
    snapshot.routeConfig.path='register';
    const choice={code:'SMALL',currency:'ZAR',cycle:'MONTHLY',version:5};
    snapshot.queryParamMap=convertToParamMap({...choice,price:0});
    const wizard=TestBed.createComponent(WizardComponent).componentInstance;
    http.expectOne('/api/registration').flush({enabled:true});flushMicrotasks();
    expect(wizard.registrationReturn).toContain('currency=ZAR');
    expect(wizard.registrationReturn).not.toContain('price=');
    wizard.submit();const registration=http.expectOne('/api/registration');
    expect(registration.request.body.choice).toEqual(choice);registration.flush(null);flushMicrotasks();
  }));
  for(const path of ['contact','book-demo'])it('validates and retries '+path+' with a stable request key',fakeAsync(()=>{
    snapshot.routeConfig.path=path;
    const form=TestBed.createComponent(EnquiryComponent).componentInstance;
    http.expectOne('/api/public/pricing').flush(response);
    void form.submit();expect(form.error()).toBeTruthy();
    form.form.patchValue({name:'Jo Example',email:'example@example.test',business:'Example',privacy:true,
      ...(form.demo?{date:'2030-01-01',time:'12:00'}:{})});
    const endpoint='/api/public/'+(form.demo?'demo-requests':'contact-enquiries');
    void form.submit();void form.submit();const req=http.expectOne(endpoint);
    expect(req.request.body.marketingConsent).toBeFalse();
    req.flush(null,{status:503,statusText:'Unavailable'});flushMicrotasks();
    void form.submit();const retry=http.expectOne(endpoint);
    expect(retry.request.body.requestId).toBe(req.request.body.requestId);
    retry.flush(null);flushMicrotasks();expect(form.sent()).toBeTrue();
  }));
  it('keeps only consented campaign tags when registration is the landing page',()=>{
    snapshot.routeConfig.path='register';
    snapshot.queryParamMap=convertToParamMap({utm_source:'Partner',utm_token:'private',email:'do-not-record'});
    TestBed.inject(VisitorService).save(true,false);
    TestBed.createComponent(WizardComponent);
    http.expectOne('/api/registration').flush({enabled:true});
    http.expectOne('/api/public/website').flush({analytics:true});
    const visit=http.expectOne('/api/public/visits');
    expect(visit.request.body.attribution.first.source).toBe('Partner');
    expect(JSON.stringify(visit.request.body)).not.toContain('private');
    expect(JSON.stringify(visit.request.body)).not.toContain('do-not-record');
    visit.flush(null);
  });
  it('requires consent, records limited first and last touches and clears rejected analytics',()=>{
    const visitor=TestBed.inject(VisitorService);
    visitor.visit('/?utm_source=First&password=never#private');
    http.expectOne('/api/public/website').flush({analytics:true});
    http.expectNone('/api/public/visits');
    visitor.save(true,false);
    expect(JSON.stringify(http.expectOne('/api/public/visits').request.body)).not.toContain('never');
    visitor.visit('/pricing?utm_source=Second');
    const event=http.expectOne('/api/public/visits');
    expect(event.request.body.attribution.first.source).toBe('First');expect(event.request.body.attribution.last.source).toBe('Second');
    event.flush(null);visitor.save(false,false);expect(visitor.attribution()).toBeNull();
  });
});
