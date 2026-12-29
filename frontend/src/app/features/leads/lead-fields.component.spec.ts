import { TestBed } from '@angular/core/testing';
import { fieldError, LeadFieldsComponent, requiredAt } from './lead-fields.component';
import { FieldDefinition, StageDefinition } from './lead-schema';
import { eventText } from './activity';
import { destinations } from './transition.component';

describe('Configured lead fields and transitions', () => {
  const field: FieldDefinition = {id:'budget',version:1,key:'budget',label:'Estimated budget',type:'NUMBER',options:[],
    defaultValue:100,required:true,archived:false,displayOrder:0,description:'Projected spend',serviceIds:['property'],
    stageIds:['qualified'],min:0,max:50000};
  const stage: StageDefinition = {id:'new',category:'NEW',name:'Enquiry',colour:'#ffffff',qualificationRequired:false,
    archived:false,allowedTransitions:['site'],requiredFieldIds:[]};

  it('applies stage and service requirements, defaults and range validation', () => {
    const fixture = TestBed.createComponent(LeadFieldsComponent);
    fixture.componentRef.setInput('schema',{fields:[field,{...field,id:'archived',archived:true}],pipelines:[{id:'sales',stages:[stage]}]});
    fixture.componentRef.setInput('serviceId','property');
    fixture.componentRef.setInput('pipelineId','sales');
    fixture.detectChanges();
    const component = fixture.componentInstance;
    expect(component.read()).toEqual({budget:100});
    expect(requiredAt(field,stage)).toBeFalse();
    expect(requiredAt(field,{...stage,id:'qualified'})).toBeTrue();
    expect(requiredAt({...field,required:false},{...stage,requiredFieldIds:['budget']})).toBeTrue();
    component.values()['budget'] = -1;
    expect(component.read()).toBeNull();
    fixture.componentRef.setInput('serviceId','training');
    fixture.detectChanges();
    expect(component.read()).toEqual({});
  });

  it('validates dates, selections and explicit false values', () => {
    expect(fieldError({...field,type:'DATE'},'2026-02-29')).toBeTruthy();
    expect(fieldError({...field,type:'MULTI_SELECT',options:['Online']},['Campus'])).toBeTruthy();
    expect(fieldError({...field,type:'BOOLEAN',stageIds:[]},false)).toBe('');
    expect(fieldError({...field,type:'BOOLEAN',stageIds:[]},null)).toBeTruthy();
  });

  it('uses the stage identity for transitions and retains saved historical labels', () => {
    const pipeline = {id:'sales',name:'Sales',version:1,lostReasons:[],reopenPolicy:'INHERIT',archived:false,
      stages:[stage,{...stage,id:'site',name:'Site inspection',category:'CONTACTED'}]};
    expect(destinations('NEW',pipeline,'new')).toEqual(['site']);
    expect(eventText({eventType:'STAGE_CHANGED',details:{previousStage:'NEW',previousStageName:'Initial',
      newStage:'CONTACTED',newStageName:'Site visit'}})).toBe('Moved from Initial to Site visit');
    expect(eventText({eventType:'ROUTING_DECISION',details:{summary:'Assigned via Admissions v2'}})).toBe('Assigned via Admissions v2');
  });
});
