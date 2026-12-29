import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import {CommonModule} from '@angular/common';
import {Component, EventEmitter, HostListener, Input, OnChanges, Output} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {FacebookView, FormQuestion, NamedId} from './facebook-api';

interface Rule {
  source: string; destination: string; required: boolean; transform: string;
  defaultValue?: string; choices: Record<string, string>;
}
interface Configuration {
  rules: Rule[]; defaultServiceId?: string | null; phoneCountryCode?: string; phoneTrunkPrefix?: string; basedOnVersion?: number;
}
interface Destination { key: string; label: string; type: string; options: string[] }
interface Mapping {
  configuration: Configuration | null; suggestions: Configuration; destinations: Destination[];
  questions: FormQuestion[]; services: NamedId[];
  history: {id: string; version: number; active: boolean; createdAt: string; createdBy: string}[];
  activeVersionId?: string;
}
interface Preview { values: Record<string, unknown>; errors: string[] }

@Component({
  selector: 'app-facebook-mapping', standalone: true, imports: [WorkspaceDatePipe, CommonModule, FormsModule],
  templateUrl: './facebook-mapping.component.html', styleUrl: './facebook.component.css'
})
export class FacebookMappingComponent extends FacebookView implements OnChanges {
  @Input({required: true}) formId = '';
  @Input() formName = '';
  @Output() saved = new EventEmitter<void>();
  model?: Mapping;
  config: Configuration = {rules: []};
  initial = '';
  destinationSearch = '';
  samples: Record<string,string> = Object.create(null);
  choiceKeys: Record<string,string> = Object.create(null);
  errors: string[] = [];
  preview?: Preview;
  validated = false;
  fieldLabel = '';
  fieldType = 'SHORT_TEXT';
  fieldOptions = '';
  readonly types = ['SHORT_TEXT','LONG_TEXT','NUMBER','DECIMAL','CURRENCY','DATE','BOOLEAN','SINGLE_SELECT','MULTI_SELECT','EMAIL','PHONE'];
  historyPage = 0;
  moreHistory = false;
  historicalConfig?: Configuration;
  get path() { return 'integrations/facebook/forms/' + encodeURIComponent(this.formId) + '/mapping'; }
  get dirty() { return !!this.initial && this.initial !== JSON.stringify(this.config); }
  get canSave() { return !!this.model && !this.busy; }
  ngOnChanges() {
    this.clearRequests();
    this.model = undefined;
    this.initial = '';
    this.errors = [];
    this.samples = Object.create(null);
    this.choiceKeys = Object.create(null);
    this.historicalConfig = undefined;
    this.validated = false;
    this.preview = undefined;
    if (this.formId) this.load();
  }
  load() {
    this.request<Mapping>('mapping', 'GET', this.path, null, model => this.setEditor(model));
  }
  private setEditor(model: Mapping) {
    this.model = model;
    this.config = this.prepare(model.configuration ?? model.suggestions);
    this.initial = JSON.stringify(this.config);
    this.historyPage=0;this.moreHistory=model.history.length===25;
    for (const q of model.questions) this.samples[q.key] ??= this.sample(q);
  }
  loadOlderVersions() {
    const page = this.historyPage+1;
    this.request<Mapping['history']>('history','GET',this.path+'/history?page='+page+'&size=25',null,rows=>{
      if(this.model) this.model={...this.model,history:[...this.model.history,...rows]};
      this.historyPage=page;this.moreHistory=rows.length===25;
    });
  }
  showRevision(id:string) {
    this.historicalConfig=undefined;
    this.request<Configuration>('revision','GET',this.path+'/history/'+encodeURIComponent(id),null,v=>this.historicalConfig=v);
  }
  private prepare(configuration: Configuration) {
    const copy = structuredClone(configuration);
    copy.rules = this.model!.questions.map(q => {
      const rule = copy.rules.find(r => r.source === q.key) ??
        {source: q.key, destination: '', transform: 'AUTO', required: !!q.required};
      return {...rule, choices: Object.assign(Object.create(null), 'choices' in rule ? rule.choices : {})};
    });
    return copy;
  }
  private sample(q: FormQuestion) {
    if (q.options?.length) return q.options[0];
    const key = (q.key + ' ' + q.type).toLowerCase();
    if (key.includes('email')) return 'alex@example.test';
    if (key.includes('phone')) return '+12025550124';
    if (key.includes('date')) return '2026-04-16';
    if (/number|amount|budget/.test(key)) return '125';
    if (/bool|consent/.test(key)) return 'yes';
    if (key.includes('name')) return 'Alex Sample';
    return 'Sample answer';
  }
  optionsFor(rule: Rule) {
    const search = this.destinationSearch.trim().toLowerCase();
    return this.model?.destinations.filter(d => d.key !== 'IGNORE' &&
      (d.key === rule.destination || (d.label + ' ' + d.key).toLowerCase().includes(search))) ?? [];
  }
  transformsFor(rule: Rule) {
    const type = this.model?.destinations.find(d=>d.key===rule.destination)?.type;
    const transform = type ? ({SHORT_TEXT:'TRIM',LONG_TEXT:'TRIM',CURRENCY:'DECIMAL',SINGLE_SELECT:'CHOICE',MULTI_SELECT:'CHOICE',SERVICE:'CHOICE'} as Record<string,string>)[type]??type : null;
    return transform ? ['AUTO',transform] : ['AUTO'];
  }
  assigned(key:string,rule:Rule) { return this.config.rules.some(r=>r!==rule&&r.destination===key); }
  choicesFor(q: FormQuestion, rule: Rule) {
    return [...new Set([...(q.options ?? []), ...Object.keys(rule.choices)])];
  }
  addChoice(rule: Rule) {
    const key = this.choiceKeys[rule.source]?.trim();
    if (key && !Object.hasOwn(rule.choices, key)) rule.choices[key] = '';
    this.choiceKeys[rule.source] = '';
    this.changed();
  }
  internalOptions(rule: Rule) {
    if (rule.destination === 'lead.service') return this.model?.services ?? [];
    return (this.model?.destinations.find(d => d.key === rule.destination)?.options ?? []).map(name => ({id: name, name}));
  }
  changed() { this.validated = false; this.preview = undefined; this.errors = []; this.notice = ''; }
  validate() {
    this.request<{valid: boolean; errors: string[]}>('action','POST',this.path+'/validate',this.config, v => {
      this.errors = v.errors; this.validated = v.valid;
      this.notice = v.valid ? 'The mapping is valid.' : '';
    });
  }
  previewSamples() {
    const answers = Object.fromEntries(Object.entries(this.samples).map(([key,v]) => [key, v.split(/\r?\n/).map(s => s.trim()).filter(Boolean)]));
    this.request<Preview>('action','POST',this.path+'/preview',{configuration:this.config,answers}, v => {
      this.preview = v; this.errors = v.errors;
    });
  }
  save(activate: boolean) {
    const path = this.path + (activate ? '/activate' : '');
    this.request<Mapping>('action', activate ? 'POST' : 'PUT', path, this.config, model => {
      this.setEditor(model);
      this.notice = activate ? 'Mapping activated for future processing.' : 'Mapping draft saved.';
      this.saved.emit();
    });
  }
  reset() {
    if (!this.model || !window.confirm('Replace the editor contents with automatic mapping suggestions?')) return;
    const version = this.config.basedOnVersion;
    this.config = this.prepare(this.model.suggestions);
    this.config.basedOnVersion = version;
    this.changed();
  }
  createField() {
    const options = /SELECT$/.test(this.fieldType) ? this.fieldOptions.split(/\r?\n/).map(v => v.trim()).filter(Boolean) : [];
    this.request('action','POST','custom-fields',{label:this.fieldLabel.trim(),type:this.fieldType,options},() => {
      this.fieldLabel = this.fieldOptions = '';
      this.request<Mapping>('destinations','GET',this.path,null,v => {
        if (this.model) this.model = {...this.model,destinations:v.destinations};
        this.notice = 'Workspace field created and available as a destination.';
      });
    });
  }
  canLeave() { return !this.dirty || window.confirm('Discard unsaved mapping changes?'); }
  @HostListener('window:beforeunload', ['$event'])
  warnOnClose(event: BeforeUnloadEvent) { if (this.dirty) { event.preventDefault(); event.returnValue = ''; } }
}
