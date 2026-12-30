import { TestBed, fakeAsync, flushMicrotasks } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, ActivatedRouteSnapshot, provideRouter, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { platformGuard } from '../../core/guards/access';
import { landing } from '../../core/permissions/navigation';
import { connectStages, strength, WizardComponent } from './wizard.component';
import { period, permitted } from '../platform/platform.component';

describe('Business setup',()=>{
  const member={workspaceId:'one',workspaceName:'Shop',role:'WORKSPACE_ADMIN',status:'ACTIVE',permissions:[],managedTeamCount:0,owner:true,lifecycle:'ONBOARDING'};
  const snapshot={routeConfig:{path:'register'},fragment:''};
  let http:HttpTestingController;
  beforeEach(()=>{
    snapshot.routeConfig.path='register';snapshot.fragment='';
    TestBed.configureTestingModule({imports:[WizardComponent],providers:[
      provideRouter([]),provideHttpClient(),provideHttpClientTesting(),
      {provide:ActivatedRoute,useValue:{snapshot}},
      {provide:SessionService,useValue:{me:()=>({}),membership:()=>member,workspaceId:()=>'one',restore:async()=>undefined}}
    ]});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>http.verify());
  it('requires the business fields and keeps the password out of the draft',fakeAsync(()=>{
    const fixture=TestBed.createComponent(WizardComponent);
    http.expectOne('/api/registration').flush({enabled:true});
    flushMicrotasks();fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('form').checkValidity()).toBeFalse();
    const wizard=fixture.componentInstance;
    wizard.password='long temporary phrase';wizard.profile={name:'Example'};wizard.submit();wizard.submit();
    const req=http.expectOne('/api/registration');
    expect(req.request.body.password).toBeUndefined();req.flush(null);flushMicrotasks();
    expect(wizard.step).toBe(2);
    expect(strength('tiny')).toContain('12');
  }));
  it('submits business and owner fields through the rendered form',fakeAsync(()=>{
    const fixture=TestBed.createComponent(WizardComponent);
    http.expectOne('/api/registration').flush({enabled:true,termsVersion:'v1',privacyVersion:'v2',verificationCodes:true});
    function render() {flushMicrotasks();fixture.detectChanges();flushMicrotasks();fixture.detectChanges();}
    const form=()=>fixture.nativeElement.querySelector('form') as HTMLFormElement;
    const type=(name:string,value:string)=>{
      const element=form().querySelector<HTMLInputElement>('[name="'+name+'"]')!;
      element.value=value;element.dispatchEvent(new Event('input'));
    };
    render();
    type('business','Studio');type('country','Zimbabwe');type('industry','Retail');
    type('phone','+263770000000');type('contact','desk@example.test');
    render();form().requestSubmit();render();
    const draft=http.expectOne('/api/registration');
    expect(draft.request.body.profile.country).toBe('Zimbabwe');
    draft.flush(null);render();
    type('first','Demo');type('last','User');type('email','account@example.test');type('mobile','+263770000000');
    type('password','testing fictional entries');type('confirmation','testing fictional entries');
    form().querySelector<HTMLInputElement>('[name=terms]')!.click();
    form().querySelector<HTMLInputElement>('[name=privacy]')!.click();
    render();form().requestSubmit();render();
    const admin=http.expectOne('/api/registration/admin');
    expect(admin.request.body.requestId).toEqual(draft.request.body.requestId);
    expect(admin.request.body.privacyVersion).toBe('v2');
    admin.flush({pending:true});render();
    expect(fixture.componentInstance.step).toBe(3);
    expect(fixture.componentInstance.password).toBe('');
    expect(form().checkValidity()).toBeFalse();
    const navigate=spyOn(TestBed.inject(Router),'navigateByUrl').and.resolveTo(true);
    type('code','00123456');type('password','testing fictional entries');render();
    form().requestSubmit();render();
    const verify=http.expectOne('/api/registration/verify-code');
    expect(verify.request.body).toEqual({email:'account@example.test',code:'00123456',password:'testing fictional entries'});
    verify.flush({});render();
    expect(fixture.componentInstance.code).toBe('');
    expect(navigate).toHaveBeenCalledWith('/onboarding',{replaceUrl:true});
  }));
  it('resends from a fresh visit without requiring a code or password',fakeAsync(()=>{
    snapshot.routeConfig.path='resend';
    const fixture=TestBed.createComponent(WizardComponent);
    http.expectOne('/api/registration').flush({verificationCodes:true});
    flushMicrotasks();fixture.detectChanges();flushMicrotasks();
    const wizard=fixture.componentInstance;
    wizard.email='owner@example.test';
    fixture.nativeElement.querySelector('.actions button[type=button]').click();
    const request=http.expectOne('/api/registration/resend');
    expect(request.request.body).toEqual({email:wizard.email});
    request.flush(null);flushMicrotasks();fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[autocomplete=one-time-code]')).toBeTruthy();
  }));
  it('allows a copied verification link without following it or sending the URL',fakeAsync(()=>{
    snapshot.routeConfig.path='verify';
    const navigate=spyOn(TestBed.inject(Router),'navigateByUrl').and.resolveTo(true);
    const fixture=TestBed.createComponent(WizardComponent);
    http.expectOne('/api/registration').flush({verificationCodes:false});
    flushMicrotasks();fixture.detectChanges();
    const wizard=fixture.componentInstance;
    wizard.toggleLink();
    wizard.password='testing fictional entries';
    wizard.copiedLink='https://example.test/join#'+'x'.repeat(43);
    wizard.submit();flushMicrotasks();
    http.expectNone('/api/registration/verify');
    expect(wizard.error()).toContain('complete');
    wizard.copiedLink='http://localhost:4200/verify#'+'x'.repeat(43);
    wizard.submit();
    const request=http.expectOne('/api/registration/verify');
    expect(request.request.body).toEqual({token:'x'.repeat(43),password:wizard.password});
    request.flush({});flushMicrotasks();
    expect(navigate).toHaveBeenCalledWith('/onboarding',{replaceUrl:true});
  }));
  it('saves configuration, skips optional setup and launches from server readiness',fakeAsync(()=>{
    snapshot.routeConfig.path='onboarding';
    const navigate=spyOn(TestBed.inject(Router),'navigateByUrl').and.resolveTo(true);
    const fixture=TestBed.createComponent(WizardComponent);
    const base='/api/workspaces/one/onboarding';
    function render() {flushMicrotasks();fixture.detectChanges();flushMicrotasks();fixture.detectChanges();}
    const data={profile:JSON.stringify({name:'Shop',industry:'Retail',country:'Zimbabwe',phone:'+263770000000',email:'desk@example.test'}),
      timezone:'Africa/Harare',zones:['Africa/Harare'],currency:'USD',currencies:['USD'],dateFormat:'DD/MM/YYYY',timeFormat:'24h',
      automatic:false,services:[{name:'Sales',active:true}],pipeline:{stages:['NEW','WON','LOST'].map(category=>({
        name:category,category,id:category,colour:'#1782db',archived:false,qualificationRequired:false,allowedTransitions:[]}))},
      teams:[],channels:[],invitations:[],checks:{verified:true,services:true,steps:true}};
    function load(step:number) {http.expectOne(base).flush({...data,step});render();}
    const submit=()=>{fixture.nativeElement.querySelector('form').requestSubmit();render();};
    load(4);submit();
    const save=http.expectOne(base);
    expect(save.request.method).toBe('PUT');
    expect(save.request.body.pipeline.stages[0].allowedTransitions).toEqual(['WON','LOST']);
    save.flush(null);render();load(5);
    for(const n of [5,6]){
      submit();
      const progress=http.expectOne(base+'/progress');
      expect(progress.request.body.completed).toBe(n);
      progress.flush(null);render();load(n+1);
    }
    submit();
    http.expectOne(base+'/launch').flush({status:'ACTIVE'});render();
    expect(navigate).toHaveBeenCalledWith('/',{replaceUrl:true});
  }));
  it('resumes the step from the server and prevents an unready launch',fakeAsync(()=>{
    snapshot.routeConfig.path='onboarding';
    const fixture=TestBed.createComponent(WizardComponent);
    http.expectOne('/api/workspaces/one/onboarding').flush({step:7,profile:'{}',services:[{name:'A'}],pipeline:{stages:[]},invitations:[],channels:[],checks:{verified:false}});
    flushMicrotasks();fixture.detectChanges();
    expect(fixture.componentInstance.step).toBe(7);
    expect(fixture.nativeElement.querySelector('.btn-primary').disabled).toBeTrue();
  }));
  it('requires an explicit verification POST and shows expiry',fakeAsync(()=>{
    snapshot.routeConfig.path='verify';
    snapshot.fragment='a'.repeat(43);
    const wizard=TestBed.createComponent(WizardComponent).componentInstance;
    http.expectNone('/api/registration/verify');
    wizard.submit();http.expectOne('/api/registration/verify').flush({error:{message:'Link expired'}},{status:410,statusText:'Gone'});
    flushMicrotasks();expect(wizard.error()).toBe('Link expired');
  }));
  it('restores the authenticated session after verification',fakeAsync(()=>{
    snapshot.routeConfig.path='verify';
    snapshot.fragment='a'.repeat(43);
    const navigate=spyOn(TestBed.inject(Router),'navigateByUrl').and.resolveTo(true);
    const wizard=TestBed.createComponent(WizardComponent).componentInstance;
    wizard.submit();http.expectOne('/api/registration/verify').flush({});flushMicrotasks();
    expect(navigate).toHaveBeenCalledWith('/onboarding',{replaceUrl:true});
  }));
  it('routes based on lifecycle and denies business owners the platform portal',()=>{
    expect(landing(member)).toBe('/onboarding');
    expect(landing({...member,owner:false})).toBe('/status');
    expect(landing({...member,lifecycle:'SUSPENDED'})).toBe('/status');
    const result=TestBed.runInInjectionContext(()=>platformGuard({} as ActivatedRouteSnapshot,{url:'/platform'} as RouterStateSnapshot));
    expect((result as UrlTree).toString()).toBe('/denied');
  });
  it('uses typed outcomes and omits retired stages from all transitions',()=>{
    const stages=['NEW','CONTACTED','WON','LOST'].map(category=>({category,id:category,name:'Custom',colour:'#002244',qualificationRequired:false,archived:category==='CONTACTED',allowedTransitions:[] as string[]}));
    connectStages(stages);
    expect(stages[0].allowedTransitions).toEqual(['WON','LOST']);
    expect(stages[2].allowedTransitions).toEqual([]);
  });
  it('filters inclusive UTC dates and protects platform admins from account suspension',()=>{
    expect(period('previous',new Date('2024-03-15T00:00Z'))).toEqual({start:'2024-02-01',end:'2024-02-29'});
    expect(permitted('users',{status:'ACTIVE',protected:true})).toEqual([]);
    expect(permitted('businesses',{status:'PENDING_APPROVAL'})).toEqual(['APPROVE']);
    expect(permitted('businesses',{status:'SUSPENDED'})).toEqual(['REACTIVATE']);
  });
});
