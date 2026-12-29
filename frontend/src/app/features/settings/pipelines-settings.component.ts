import { Component } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { requestId } from '../../shared/utilities/request-id';
import { LeadSchema, PipelineDefinition, StageDefinition } from '../leads/lead-schema';
import { nextStages, stageIds, stageTitle, terminal } from '../leads/lead.models';
import { CatalogueEditor, EditorFeedbackComponent, MultipleOptionsComponent } from './catalogue-editor';

type PipelineDraft = PipelineDefinition & {mappings?: Record<string,string>};

export function initialStages(): StageDefinition[] {
  const ids = new Map(stageIds.map(category => [category, requestId()]));
  return stageIds.map((category,i) => ({
    id:ids.get(category)!, name:stageTitle(category), category, archived:false,
    colour:['#1677ff','#08979c','#722ed1','#d46b08','#389e0d','#cf1322'][i],
    qualificationRequired:['QUALIFIED','PROPOSAL_SENT','WON'].includes(category), requiredFieldIds:[],
    allowedTransitions:terminal(category) ? [] : [...nextStages[category], 'WON','LOST'].map(value => ids.get(value)!)
  }));
}

@Component({
  selector:'app-pipelines-settings',
  imports:[FormsModule, EditorFeedbackComponent, MultipleOptionsComponent],
  templateUrl:'./pipelines-settings.component.html',
  styles:[`
    .stage-row {border:1px solid var(--bs-border-color);border-inline-start:5px solid;
      border-radius:.5rem;padding:.8rem;overflow-wrap:anywhere}
    .stage-name {flex:1;text-align:left;min-width:7rem;white-space:normal}
    .stage-row[draggable="true"] {cursor:grab}
    .action-bar {position:sticky;bottom:0;padding-block:.75rem;background:var(--bs-body-bg);z-index:1}
  `]
})
export class PipelinesSettingsComponent extends CatalogueEditor<LeadSchema,PipelineDraft> {
  readonly categories = stageIds;
  readonly label = stageTitle;
  readonly closed = terminal;
  expanded = '';
  dragged = -1;

  constructor() { super('settings/lead-schema'); }

  start(source?: PipelineDefinition, duplicate = false) {
    const draft: PipelineDraft = source ? {...source,mappings:{}} : {
      name:'',id:'',version:0,archived:false,lostReasons:[],reopenPolicy:'INHERIT',stages:initialStages(),mappings:{}
    };
    if (duplicate) {
      draft.id = '';
      draft.version = 0;
      draft.name += ' copy';
      draft.archived = false;
    }
    this.edit(draft);
    this.expanded = draft.stages[0]?.id || '';
  }
  fields() { return this.data()!.fields.filter(f => !f.archived).map(f => ({id:f.id,name:f.label})); }
  existing(stage: StageDefinition) {
    return this.data()!.pipelines.find(p => p.id === this.draft!.id)?.stages.find(s => s.id === stage.id);
  }
  addStage() {
    const stages = this.draft!.stages;
    const stage: StageDefinition = {
      id:requestId(),name:'',category:'CONTACTED',colour:'#1677ff',qualificationRequired:false,
      archived:false,requiredFieldIds:[],allowedTransitions:stages.filter(s => !s.archived && terminal(s.category)).map(s => s.id)
    };
    const lastOpen = stages.filter(s => !s.archived && !terminal(s.category)).pop();
    lastOpen?.allowedTransitions.push(stage.id);
    stages.splice(lastOpen ? stages.indexOf(lastOpen) + 1 : 0,0,stage);
    this.expanded = stage.id;
  }
  move(from:number,to:number) {
    const stages = this.draft!.stages;
    if (from >= 0 && to >= 0 && from < stages.length && to < stages.length && from !== to) {
      stages.splice(to,0,stages.splice(from,1)[0]);
    }
    this.dragged = -1;
  }
  targets(stage: StageDefinition) {
    return this.draft!.stages.filter(s => !s.archived && s !== stage);
  }
  remapOptions(stage: StageDefinition) { return this.targets(stage).filter(s => !terminal(s.category)); }
  archive(stage:StageDefinition) {
    const d = this.draft!;
    if (stage.archived) {
      for (const s of d.stages) s.allowedTransitions = s.allowedTransitions.filter(id => id !== stage.id);
    } else delete d.mappings![stage.id];
  }
  save(d:PipelineDraft) {
    this.error.set('');
    if (!d.name.trim() || d.stages.some(s => !s.name.trim())) {
      this.error.set('Name the pipeline and each stage.'); return;
    }
    if ((d.archived || d.stages.some(s => s.archived && this.existing(s)?.archived === false)) &&
        !confirm('Apply these archive and stage mapping changes? Leads in mapped stages will move.')) return;
    const mappings = Object.fromEntries(Object.entries(d.mappings ?? {}).filter(([,target]) => !!target));
    this.persist('settings/pipelines',{...d,id:d.id || null,mappings,
      lostReasons:d.lostReasons.map(s => s.trim()).filter(Boolean)},'Pipeline saved.');
  }
}
