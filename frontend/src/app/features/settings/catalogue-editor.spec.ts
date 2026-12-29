import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { FieldsSettingsComponent } from './fields-settings.component';
import { initialStages, PipelinesSettingsComponent } from './pipelines-settings.component';
import { ServicesSettingsComponent } from './services-settings.component';

describe('Workspace catalogue editors', () => {
  const schema = {defaultPipelineId:'sales',pipelines:[],fields:[],services:[]};
  let api: jasmine.SpyObj<WorkspaceApi>;

  beforeEach(() => {
    api = jasmine.createSpyObj('api',['get','post']);
    api.get.and.returnValue(of({...schema,teams:[],members:[]}));
    api.get.withArgs('settings/services').and.returnValue(of([]));
    api.post.and.returnValue(of(schema));
    TestBed.configureTestingModule({providers:[{provide:WorkspaceApi,useValue:api}]});
  });

  it('validates numeric defaults and saves a typed custom field', () => {
    const fixture = TestBed.createComponent(FieldsSettingsComponent);
    const editor = fixture.componentInstance;
    editor.add();
    const field = editor.draft!;
    Object.assign(field,{type:'NUMBER',key:'budget',label:'Estimated budget',min:0,defaultValue:-1});
    fixture.detectChanges();
    editor.save(field);
    expect(editor.error()).toContain('Default value');
    expect(api.post).not.toHaveBeenCalled();
    field.defaultValue = 0;
    editor.save(field);
    expect(api.post).toHaveBeenCalledWith('settings/fields',jasmine.objectContaining({id:null,key:'budget',defaultValue:0}));
  });

  it('preserves transition identities across reordering and removes links to retired stages', () => {
    const fixture = TestBed.createComponent(PipelinesSettingsComponent);
    const editor = fixture.componentInstance;
    const sales = {id:'sales',name:'Sales',version:3,archived:false,stages:initialStages(),lostReasons:[],reopenPolicy:'INHERIT'};
    editor.data.set({...schema,pipelines:[sales]});
    editor.start(sales);
    const draft = editor.draft!;
    const [entry,contacted] = draft.stages;
    editor.move(1,2);
    fixture.detectChanges();
    expect(draft.stages[2].id).toBe(contacted.id);
    expect(entry.allowedTransitions).toContain(contacted.id);
    contacted.archived = true;
    editor.archive(contacted);
    expect(entry.allowedTransitions).not.toContain(contacted.id);
    spyOn(window,'confirm').and.returnValue(false);
    expect(editor.canLeave()).toBeFalse();
    editor.save(draft);
    expect(api.post).not.toHaveBeenCalled();
  });

  it('shows dependencies before deactivation and keeps the saved version and service eligibility', () => {
    const fixture = TestBed.createComponent(ServicesSettingsComponent);
    const editor = fixture.componentInstance;
    const service = {id:'svc',name:'Design',active:true,description:'',leads:4,rules:0,forms:0,fields:2,
      defaultPipelineId:'sales',teamIds:['studio'],memberIds:[],version:3};
    editor.data.set([service]);
    editor.edit(service);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('4 leads');
    editor.draft!.active = false;
    spyOn(window,'confirm').and.returnValue(true);
    editor.save(editor.draft!);
    expect(api.post).toHaveBeenCalledWith('settings/services',{...service,active:false});
  });
});
