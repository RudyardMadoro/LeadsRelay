import {HttpClient,HttpHandler,provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {ComponentFixture, TestBed} from '@angular/core/testing';
import {FacebookIntegrationsComponent} from './facebook-integrations.component';
import {FacebookMappingComponent} from './facebook-mapping.component';
import {FacebookSubmissionsComponent} from './facebook-submissions.component';
import {FacebookSourceComponent} from './facebook-source.component';
import {SubmissionDetail} from './facebook-api';
import {AppComponent} from './app.component';

describe('Facebook Lead Ads workspace screens', () => {
  const workspace = '/api/workspaces/west/';
  const base = workspace + 'integrations/facebook';
  const page = {id:'connection',pageId:'provider-page',name:'Test Page',enabled:true,environment:'SANDBOX',verificationState:'VERIFIED',
    webhookSubscribed:true,permissions:['leads_retrieval'],testReady:true,productionReady:false};
  const form = {id:'form',pageConnectionId:'connection',externalFormId:'provider-form',name:'Contact request',available:true,
    enabled:true,providerStatus:'ACTIVE',mappingStatus:'ACTIVE',questions:[],failedCount:0,submissionCount:1};
  const config = {rules:[{source:'email',destination:'contact.email',transform:'EMAIL',required:true,choices:{}}],
    defaultServiceId:'service',basedOnVersion:2};
  const editor = {configuration:config,suggestions:config,history:[],activeVersionId:'v2',
    questions:[{key:'email',type:'EMAIL',label:'Work email',required:true,options:[]}],
    services:[{id:'service',name:'Support'}],destinations:[{key:'contact.email',type:'EMAIL',label:'Contact email',options:[]}]};
  const submission:SubmissionDetail = {id:'s1',externalLeadId:'90071992547409931234',pageId:'provider-page',pageName:'Test Page',
    formId:'provider-form',formName:'Contact request',receivedAt:'2026-01-01T11:00:00Z',status:'REVIEW_REQUIRED',
    attemptCount:1,retrievalAttempts:1,version:7,correlationId:'correlation',failureReason:'Review the supplied email.',
    answers:{topics:['Repairs','Consultation']},questionLabels:{topics:'Topics of interest'},mappedValues:{'custom.field':['Repairs','Consultation']},
    mappedLabels:{'custom.field':'Requested work'},attribution:{platform:'Instagram',adSetId:'set123'},history:[]};
  let http:HttpTestingController;
  beforeEach(()=>{
    TestBed.configureTestingModule({providers:[provideHttpClient(),provideHttpClientTesting()]});
    // The existing app imports HttpClientModule in several standalone components.
    TestBed.overrideComponent(AppComponent,{add:{providers:[{provide:HttpClient,
      useFactory:(handler:HttpHandler)=>new HttpClient(handler),deps:[HttpTestingController]}]}});
    http=TestBed.inject(HttpTestingController);
  });
  afterEach(()=>http.verify());
  const list=(items:unknown[])=>({items,total:items.length,page:0,size:20});
  function button(f:ComponentFixture<unknown>,text:string):HTMLButtonElement {
    return Array.from(f.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>).find(b=>b.textContent?.trim()===text)!;
  }
  function dashboard(admin=true,review=true) {
    const f=TestBed.createComponent(FacebookIntegrationsComponent);
    f.componentRef.setInput('workspace','west');f.componentRef.setInput('canConfigure',admin);f.componentRef.setInput('canReview',review);
    f.detectChanges();
    if(admin||review)http.expectOne(workspace+'facebook/summary').flush({connectedPageCount:1,activeFormCount:2,pendingReviewCount:3,unhealthyPageCount:0});
    f.detectChanges();return f;
  }
  function mapping() {
    const f=TestBed.createComponent(FacebookMappingComponent);
    f.componentRef.setInput('workspace','west');f.componentRef.setInput('formId','form');f.componentRef.setInput('formName','Contact request');
    f.detectChanges();http.expectOne(base+'/forms/form/mapping').flush(editor);f.detectChanges();return f;
  }
  function queue() {
    const f=TestBed.createComponent(FacebookSubmissionsComponent);
    f.componentRef.setInput('workspace','west');f.componentRef.setInput('reviewOnly',true);f.detectChanges();
    http.expectOne(workspace+'facebook/filters?review=true').flush({pages:[],forms:[]});
    http.expectOne(workspace+'services').flush([{id:'service',name:'Support'}]);
    http.expectOne(r=>r.url.startsWith(workspace+'facebook/submissions?')).flush(list([submission]));f.detectChanges();
    return f;
  }
  it('shows administrators verified Page assets and discovers forms with a server-managed credential',()=>{
    const f=dashboard(true,false);
    expect(button(f,'Review submissions')).toBeUndefined();
    button(f,'Configure Facebook Lead Ads').click();f.detectChanges();
    http.expectOne(base+'/pages').flush([]);http.expectOne(base+'/available-pages').flush([{pageId:'provider-page',name:'Test Page'}]);
    f.detectChanges();expect(f.nativeElement.textContent).toContain('No Pages are connected');
    button(f,'Verify and connect').click();
    const connect=http.expectOne(base+'/pages');expect(connect.request.body).toEqual({pageId:'provider-page',environment:'SANDBOX'});connect.flush(page);
    http.expectOne(base+'/pages').flush([page]);http.expectOne(base+'/available-pages').flush([]);
    http.expectOne(r=>r.url.startsWith(base+'/pages/connection/forms?')).flush(list([]));f.detectChanges();
    button(f,'Refresh forms from Facebook').click();http.expectOne(base+'/pages/connection/forms/sync').flush({count:1});
    http.expectOne(r=>r.url.startsWith(base+'/pages/connection/forms?')).flush(list([form]));f.detectChanges();
    button(f,'Contact request').click();http.expectOne(base+'/forms/form').flush(form);f.detectChanges();
    expect(button(f,'Configure field mapping')).toBeDefined();
    expect(f.nativeElement.querySelector('input[type=password]')).toBeNull();
  });
  it('allows managers to review without showing admin controls, and hides the panel for other roles',()=>{
    const f=dashboard(false,true);expect(button(f,'Review submissions')).toBeDefined();expect(button(f,'Configure Facebook Lead Ads')).toBeUndefined();
    f.componentRef.setInput('canReview',false);f.detectChanges();
    expect(f.nativeElement.textContent.trim()).toBe('');
  });
  it('opens the connected Page for an unknown form and verifies or reconnects it with a server credential',()=>{
    const f=dashboard(),c=f.componentInstance;
    c.editFromReview({...submission,pageConnectionId:'connection',instantFormId:undefined});
    const flushPages=()=>{
      http.expectOne(base+'/pages').flush([page]);http.expectOne(base+'/available-pages').flush([]);
      http.expectOne(r=>r.url.startsWith(base+'/pages/connection/forms?')).flush(list([]));f.detectChanges();
    };
    flushPages();expect(c.section).toBe('Pages and forms');expect(c.page?.id).toBe('connection');
    button(f,'Verify health').click();http.expectOne(base+'/pages/connection/verify').flush(page);flushPages();
    button(f,'Reconnect with server credential').click();const req=http.expectOne(base+'/pages/connection/reconnect');
    expect(req.request.body).toEqual({});req.flush(page);flushPages();
  });
  it('renders suggested destinations, surfaces validation errors and previews multiple sample answers',()=>{
    const f=mapping(), c=f.componentInstance;
    expect(f.nativeElement.textContent).toContain('Contact email');button(f,'Validate').click();
    const check=http.expectOne(base+'/forms/form/mapping/validate');expect(check.request.body.basedOnVersion).toBe(2);
    check.flush({valid:false,errors:['Choose a service.']});f.detectChanges();expect(f.nativeElement.textContent).toContain('Choose a service.');
    c.samples['email']='one@example.test\ntwo@example.test';button(f,'Preview sample answers').click();
    const req=http.expectOne(base+'/forms/form/mapping/preview');
    expect(req.request.body.answers.email).toEqual(['one@example.test','two@example.test']);
    req.flush({values:{'contact.email':'one@example.test'},errors:[]});f.detectChanges();expect(f.nativeElement.textContent).toContain('Mapped sample answers');
  });
  it('warns about unsaved edits, saves a draft, and activates a revision explicitly',()=>{
    const f=mapping(),c=f.componentInstance;
    c.config.rules[0].required=false;c.changed();expect(c.dirty).toBeTrue();
    spyOn(window,'confirm').and.returnValue(false);expect(c.canLeave()).toBeFalse();
    button(f,'Save draft').click();const save=http.expectOne(base+'/forms/form/mapping');expect(save.request.method).toBe('PUT');
    save.flush(editor);f.detectChanges();expect(c.dirty).toBeFalse();
    button(f,'Activate mapping').click();http.expectOne(base+'/forms/form/mapping/activate').flush(editor);
    f.detectChanges();expect(f.nativeElement.textContent).toContain('Mapping activated');
  });
  it('creates reusable custom fields without losing mapping edits',()=>{
    const f=mapping(),c=f.componentInstance;c.config.rules[0].transform='AUTO';c.fieldType='MULTI_SELECT';c.fieldLabel='Interests';c.fieldOptions='A\nB';
    c.createField();const post=http.expectOne(workspace+'custom-fields');expect(post.request.body.options).toEqual(['A','B']);post.flush({id:'cf'});
    http.expectOne(base+'/forms/form/mapping').flush({...editor,destinations:[{key:'custom.cf',label:'Interests',type:'MULTI_SELECT',options:['A','B']}]});
    expect(c.config.rules[0].transform).toBe('AUTO');expect(c.model?.destinations[0].label).toBe('Interests');
  });
  it('filters the paginated review queue and renders empty and error states',()=>{
    const f=queue(),c=f.componentInstance;
    c.criteria.search='Pat & Co';c.criteria.formId='provider-form';c.criteria.sort='oldest';c.load(0);
    const req=http.expectOne(r=>r.url.startsWith(workspace+'facebook/submissions?'));
    const query=new URL(req.request.url,'https://example.test').searchParams;
    expect(query.get('search')).toBe('Pat & Co');expect(query.get('formId')).toBe('provider-form');expect(query.get('reviewOnly')).toBe('true');
    f.detectChanges();expect(f.nativeElement.textContent).toContain('Loading submission information');req.flush(list([]));
    f.detectChanges();expect(f.nativeElement.textContent).toContain('No submissions need review');
    c.load(0);http.expectOne(r=>r.url.startsWith(workspace+'facebook/submissions?')).flush({}, {status:403,statusText:'Forbidden'});
    f.detectChanges();expect(f.nativeElement.textContent).toContain('permissions do not allow');
  });
  it('requires a reason for retrieval retry and refreshes the durable submission',()=>{
    const f=queue();
    button(f,submission.externalLeadId).click();http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,answers:{}});f.detectChanges();
    expect(button(f,'Retry retrieval').disabled).toBeTrue();f.componentInstance.reason='Page credential replaced.';f.detectChanges();button(f,'Retry retrieval').click();
    const action=http.expectOne(workspace+'facebook/submissions/s1/retry');expect(action.request.body).toEqual({version:7,reason:'Page credential replaced.'});
    action.flush(null);http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,status:'RECEIVED'});http.expectOne(r=>r.url.includes('/submissions?')).flush(list([]));
    f.detectChanges();expect(button(f,'Retry retrieval')).toBeUndefined();
  });
  it('sends a confirmed versioned reconciliation with source values, contact and service',()=>{
    const f=queue(),c=f.componentInstance;c.open(submission.id);
    http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,retrievedAt:submission.receivedAt,contactMatches:[{id:'contact',displayName:'A Sample',matchReasons:['Email']}]});f.detectChanges();
    expect(f.nativeElement.textContent).toContain('A Sample · Email');expect(button(f,'Retry retrieval')).toBeUndefined();
    c.contactChoice='contact';c.leadChoice='new';c.serviceId='service';c.reason='Identity confirmed';c.overrides=[{key:'topics',text:'One\nTwo'}];
    const confirm=spyOn(window,'confirm').and.returnValue(false);c.act('resolve');http.expectNone(workspace+'facebook/submissions/s1/resolve');
    confirm.and.returnValue(true);c.act('resolve');const req=http.expectOne(workspace+'facebook/submissions/s1/resolve');
    expect(req.request.body).toEqual({version:7,reason:'Identity confirmed',contactId:'contact',newOpportunity:true,serviceId:'service',answers:{topics:['One','Two']}});
    req.flush({}, {status:409,statusText:'Conflict'});f.detectChanges();expect(f.nativeElement.textContent).toContain('This record changed');
  });
  it('preserves multi-value answers, custom labels and ad set attribution on the assigned lead detail view',()=>{
    const f=TestBed.createComponent(FacebookSourceComponent);
    f.componentRef.setInput('workspace','west');f.componentRef.setInput('leadId','assigned-lead');f.detectChanges();
    http.expectOne(workspace+'leads/assigned-lead/facebook-submissions').flush([{...submission,disclaimerResponses:[{key:'Optional offer',checked:false},{key:'Privacy statement',checked:true}]}]);f.detectChanges();
    const content=f.nativeElement.textContent;
    for(const expected of ['Topics of interest','Repairs · Consultation','Requested work','Instagram','set123','Facebook Lead Ads Instant Form','Optional offer','Unchecked on form','Privacy statement','Checked on form'])expect(content).toContain(expected);
  });
  it('finds a visible contact and its opportunities, and records an explicit malformed-answer decision',()=>{
    const f=queue(),c=f.componentInstance;c.open('s1');
    http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,retrievedAt:submission.receivedAt,
      providerErrorReference:'trace-ref',errors:['A field has no usable question identifier.']});f.detectChanges();
    expect(f.nativeElement.textContent).toContain('trace-ref');
    c.contactSearch='Pat & Co';c.searchContacts();http.expectOne(workspace+'contacts?search=Pat%20%26%20Co').flush([{id:'pat',displayName:'Pat Sample'}]);
    c.chooseContact('pat');http.expectOne(workspace+'contacts/pat/leads').flush([{id:'existing',title:'Relevant request'}]);f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Pat Sample');expect(f.nativeElement.textContent).toContain('Relevant request');
    c.reason='Confirmed intake';c.leadChoice='existing';c.discardUnidentifiedAnswers=true;spyOn(window,'confirm').and.returnValue(true);
    c.act('resolve');const req=http.expectOne(workspace+'facebook/submissions/s1/resolve');
    expect(req.request.body.contactId).toBe('pat');expect(req.request.body.leadId).toBe('existing');expect(req.request.body.discardUnidentifiedAnswers).toBeTrue();
    req.flush(null);http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,status:'COMPLETED'});
    http.expectOne(r=>r.url.includes('/submissions?')).flush(list([]));
  });
  it('queues reprocessing of retained answers and allows reasoned dismissal of unresolved submissions',()=>{
    const f=queue(),c=f.componentInstance;c.open('s1');
    http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,retrievedAt:submission.receivedAt});f.detectChanges();
    c.reason='Mapping corrected';f.detectChanges();button(f,'Reprocess with current mapping').click();const replay=http.expectOne(workspace+'facebook/submissions/s1/reprocess');
    expect(replay.request.body.version).toBe(7);replay.flush(null);
    http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,version:8});http.expectOne(r=>r.url.includes('/submissions?')).flush(list([submission]));
    c.reason='Confirmed test record';f.detectChanges();spyOn(window,'confirm').and.returnValue(true);button(f,'Dismiss submission').click();
    const dismiss=http.expectOne(workspace+'facebook/submissions/s1/dismiss');expect(dismiss.request.body).toEqual({version:8,reason:'Confirmed test record'});dismiss.flush(null);
    http.expectOne(workspace+'facebook/submissions/s1').flush({...submission,status:'DISMISSED'});http.expectOne(r=>r.url.includes('/submissions?')).flush(list([]));
    f.detectChanges();expect(button(f,'Dismiss submission')).toBeUndefined();
  });
  it('cancels an old workspace detail request on workspace change',()=>{
    const f=TestBed.createComponent(FacebookSourceComponent);
    f.componentRef.setInput('workspace','west');f.componentRef.setInput('leadId','assigned-lead');f.detectChanges();
    const old=http.expectOne(workspace+'leads/assigned-lead/facebook-submissions');
    f.componentRef.setInput('workspace','east');f.componentRef.setInput('leadId','other-lead');f.detectChanges();expect(old.cancelled).toBeTrue();
    http.expectOne('/api/workspaces/east/leads/other-lead/facebook-submissions').flush([]);f.detectChanges();expect(f.nativeElement.textContent.trim()).toBe('');
  });
  it('filters leads as a representative and shows current custom values alongside retained submission history',()=>{
    const f=TestBed.createComponent(AppComponent),c=f.componentInstance;
    http.expectOne('/api/auth/me').flush({user:{displayName:'New owner',email:'rep@example.test'},activeWorkspaceId:'west',
      memberships:[{workspaceId:'west',workspaceName:'West',role:'SALES_REPRESENTATIVE',status:'ACTIVE',permissions:['VIEW_SALES_DATA']}]});
    http.expectOne(workspace+'services?includeInactive=true').flush([]);
    http.expectOne(r=>r.url.startsWith(workspace+'leads?')).flush(list([]));f.detectChanges();
    expect(button(f,'Integrations')).toBeUndefined();
    c.filterSource='FACEBOOK_LEAD_ADS';c.changeIntakeSource();
    http.expectOne(workspace+'facebook/filters').flush({pages:[{id:'provider-page',name:'Test Page'}],forms:[{id:'provider-form',name:'Contact request',pageId:'provider-page'}]});
    c.facebookPage='provider-page';c.facebookForm='provider-form';c.submittedFrom='2026-01-01';c.loadLeads(0);
    const listReq=http.expectOne(r=>r.url.startsWith(workspace+'leads?'));
    const query=new URL(listReq.request.url,'https://example.test').searchParams;
    expect(query.get('intakeSource')).toBe('FACEBOOK_LEAD_ADS');expect(query.get('pageId')).toBe('provider-page');
    expect(query.get('formId')).toBe('provider-form');expect(query.get('submittedFrom')).toBe('2026-01-01');
    const assigned={id:'assigned',title:'Service enquiry',status:'NEW',intakeSource:'META',intakeChannel:'FACEBOOK_LEAD_ADS',
      contact:{displayName:'Sample Contact'},service:{name:'Support',active:true}};
    listReq.flush(list([assigned]));f.detectChanges();expect(f.nativeElement.querySelector('.facebook-badge').textContent).toContain('Facebook Lead Ads');
    button(f,'Service enquiry').click();
    http.expectOne(workspace+'leads/assigned').flush({...assigned,customFields:[{id:'field',label:'Priority choices',type:'MULTI_SELECT',value:['Planning','Installation']}],estimatedBudget:1250});
    http.expectOne(r=>r.url.startsWith(workspace+'leads/assigned/activity')).flush(list([
      {eventType:'FACEBOOK_FORM_SUBMITTED',details:{summary:'Facebook Instant Form linked to existing lead: Contact request',campaign:'Winter enquiries'}},
      {eventType:'FACEBOOK_FORM_SUBMITTED',details:{summary:'Lead captured through Facebook Instant Form: First enquiry',campaign:'Unknown'}}
    ]));f.detectChanges();
    http.expectOne(workspace+'leads/assigned/facebook-submissions').flush([submission]);f.detectChanges();
    const content=f.nativeElement.textContent;
    for(const expected of ['Current lead fields','1250','Priority choices','Planning · Installation','Topics of interest'])expect(content).toContain(expected);
    const timeline=f.nativeElement.querySelector('.timeline').textContent;
    expect(timeline).toContain('Facebook Instant Form linked to existing lead: Contact request · Winter enquiries');
    expect(timeline).toContain('Lead captured through Facebook Instant Form: First enquiry');
    expect(timeline).not.toContain(' · Unknown');
  });
});
