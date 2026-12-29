import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { allowed } from '../../core/permissions/navigation';
import { FieldsSettingsComponent } from './fields-settings.component';
import { PipelinesSettingsComponent } from './pipelines-settings.component';
import { RoutingSettingsComponent } from './routing-settings.component';
import { ServicesSettingsComponent } from './services-settings.component';
import { SettingsComponent, zonedInstant } from './settings.component';

describe('Workspace settings and automatic routing', () => {
  const base = '/api/workspaces/north/';
  const actor = {id:'sam',name:'Sam',role:'SALES_REPRESENTATIVE',status:'ACTIVE',version:4,canManage:true,paused:false};
  const settings = {
    name:'North', timezone:'Africa/Harare',timezones:['Africa/Harare'],version:7,currency:'USD',reminders:[],
    automaticRouting:false,manualClaiming:true,enabledChannels:['WHATSAPP'],reopenPolicy:'REVIEW',
    teams:[{id:'renovations',name:'Renovations'}], services:[],members:[actor], pipelines:[{id:'sales',name:'Sales'}],
    defaultPipelineId:'sales',intakeTeamId:null,fallbackTeamId:null
  };
  const rule = {id:'first',version:2,name:'Renovations',priority:1,enabled:true,archived:false,
    mode:'ALL',strategy:'ROUND_ROBIN',teamId:'renovations',conditions:[{field:'city',operator:'EQUALS',values:['Harare']}]};
  const fields = [{field:'city',label:'City',type:'TEXT',operators:['EQUALS','EMPTY'],options:[]}];
  let http: HttpTestingController;
  let session: SessionService;

  beforeEach(async () => {
    TestBed.configureTestingModule({providers:[provideHttpClient(),provideHttpClientTesting(),provideRouter([])]});
    http = TestBed.inject(HttpTestingController);
    session = TestBed.inject(SessionService);
    const ready = session.restore();
    http.expectOne('/api/auth/me').flush({user:{id:'member'},activeWorkspaceId:'north',
      memberships:[{workspaceId:'north',role:'WORKSPACE_ADMIN',status:'ACTIVE',
        permissions:['VIEW_SETTINGS','MANAGE_CONFIGURATION','MANAGE_FIELDS','MANAGE_PIPELINES',
          'MANAGE_ROUTING','PREVIEW_ROUTING','MANAGE_AVAILABILITY']}]});
    await ready;
  });

  afterEach(() => http.verify());

  function setup() {
    const fixture = TestBed.createComponent(SettingsComponent);
    http.expectOne(base + 'settings').flush(structuredClone(settings));
    fixture.detectChanges();
    return fixture;
  }

  it('hides workspace settings from sales representatives without a grant', () => {
    expect(allowed({...session.membership()!,role:'SALES_REPRESENTATIVE',permissions:['VIEW_SALES_DATA']},'VIEW_SETTINGS')).toBeFalse();
  });

  it('protects unsaved edits and sends one versioned update without the member roster', () => {
    const fixture = setup();
    const page = fixture.componentInstance;
    const data = page.data()!;
    data.name = 'New name';
    spyOn(window,'confirm').and.returnValue(false);
    page.select('routing');
    expect(page.tab).toBe('general');
    page.save(data);
    page.save(data);
    const request = http.expectOne({method:'POST',url:base + 'settings'});
    expect(request.request.body.version).toBe(7);
    expect(request.request.body.members).toBeUndefined();
    request.flush({...data, version:8});
    expect(page.dirty).toBeFalse();
    expect(session.membership()?.workspaceName).toBe('New name');
  });

  it('rejects invalid timezone and incomplete escalation recipients', () => {
    const page = setup().componentInstance;
    const data = page.data()!;
    data.timezone = 'Wrong/Zone';
    page.save(data);
    expect(page.error()).toContain('timezone');
    data.timezone = settings.timezone;
    page.addReminder();
    data.reminders[0].recipient = 'MEMBER';
    page.save(data);
    expect(page.error()).toContain('recipient');
    http.expectNone(base + 'settings');
  });

  for (const section of ['service','pipeline','fields']) {
    it('protects unsaved ' + section + ' edits on tab, route and browser navigation', () => {
      const fixture = setup();
      const page = fixture.componentInstance;
      page.select(section);
      fixture.detectChanges();
      if (section === 'service') {
        http.expectOne(base + 'settings/services').flush([]);
        http.expectOne(base + 'settings').flush(structuredClone(settings));
        const editor: ServicesSettingsComponent = fixture.debugElement.query(By.directive(ServicesSettingsComponent)).componentInstance;
        editor.add();
        editor.draft!.name = 'Renovations';
      } else {
        http.expectOne(base + 'settings/lead-schema').flush({fields:[],pipelines:[],services:[],defaultPipelineId:'sales'});
        if (section === 'pipeline') {
          const editor: PipelinesSettingsComponent = fixture.debugElement.query(By.directive(PipelinesSettingsComponent)).componentInstance;
          editor.start();
          editor.draft!.name = 'Sales';
        } else {
          const editor: FieldsSettingsComponent = fixture.debugElement.query(By.directive(FieldsSettingsComponent)).componentInstance;
          editor.add();
          editor.draft!.label = 'Budget';
        }
      }
      spyOn(window,'confirm').and.returnValue(false);
      expect(page.canLeave()).toBeFalse();
      page.select('general');
      expect(page.tab).toBe(section);
      const event = new Event('beforeunload',{cancelable:true}) as BeforeUnloadEvent;
      page.beforeUnload(event);
      expect(event.defaultPrevented).toBeTrue();
    });
  }

  it('interprets pauses in the workspace timezone and rejects skipped wall times', () => {
    expect(zonedInstant('2026-03-08T02:30','America/New_York')).toBeNull();
    const page = setup().componentInstance;
    page.edit(page.data()!.members[0]);
    page.member!.paused = true;
    page.pauseUntil = '2099-01-15T16:20';
    page.saveMember(page.member!);
    const request = http.expectOne(base + 'settings/availability');
    expect(request.request.body).toEqual(jasmine.objectContaining({id:'sam',version:4,paused:true,until:'2099-01-15T14:20:00.000Z'}));
    request.flush(settings);
  });

  function routing() {
    const fixture = setup();
    fixture.componentInstance.select('routing');
    fixture.detectChanges();
    const component: RoutingSettingsComponent = fixture.debugElement.query(By.directive(RoutingSettingsComponent)).componentInstance;
    http.expectOne(base + 'routing/fields').flush(fields);
    http.expectOne(base + 'routing/rules').flush([rule,{...rule,priority:2,id:'second',name:'Other'}]);
    fixture.detectChanges();
    return {fixture,component};
  }

  it('simulates a draft without saving it or displaying internal selection IDs', () => {
    const {fixture,component} = routing();
    component.edit(component.rules()[0],true);
    const draft = component.editing()!;
    expect(draft.enabled).toBeFalse();
    draft.name = 'New intake';
    for (let i=0;i<4;i++) component.advance(draft);
    component.sample['city'] = 'Harare';
    fixture.detectChanges();
    component.preview();
    const request = http.expectOne({method:'POST',url:base + 'routing/preview'});
    expect(request.request.body.input).toEqual({city:'Harare'});
    expect(request.request.body.draft.id).toBeUndefined();
    expect(request.request.body.draft.name).toBe('New intake');
    request.flush({evaluated:[{name:'New intake',matched:true,conditions:[{field:'city',matched:true}]}],
      matchedRule:'New intake',target:'Sam',eligible:['Sam'],strategy:'ROUND_ROBIN',explanation:'Predicted assignment.'});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('City · Matched');
    expect(fixture.nativeElement.textContent).toContain('Sam');
    expect(component.rules()[0].name).toBe('Renovations');
    http.expectNone(base + 'routing/rules');
  });

  it('posts the complete versioned priority order and retains the original order after a conflict', () => {
    const {component} = routing();
    component.reorder(1,0);
    const request = http.expectOne(base + 'routing/order');
    expect(request.request.body).toEqual([{id:'second',version:2},{id:'first',version:2}]);
    request.flush({}, {status:409,statusText:'Conflict'});
    expect(component.rules()[0].id).toBe('first');
    expect(component.error()).toContain('Refresh');
  });

  it('clears stale targets and values when editing conditions', () => {
    const {component} = routing();
    component.edit(component.rules()[0]);
    const draft = component.editing()!;
    draft.strategy = 'UNASSIGNED';
    component.resetTarget(draft);
    component.changeOperator(draft.conditions[0],'EMPTY');
    expect(component.payload(draft)).toEqual(jasmine.objectContaining({
      teamId:null, membershipId:null, pool:[], conditions:[{field:'city',operator:'EMPTY',values:[]}]
    }));
  });
});
