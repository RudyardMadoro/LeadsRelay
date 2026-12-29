import { Component, DestroyRef, inject, input, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { forkJoin, Observable } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage, WorkspaceApi } from '../../core/workspace/workspace-api';
import { OptionPickerComponent } from '../../shared/components/option-picker.component';
import { label } from '../../shared/components/ui';
import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Option, Settings } from './settings.models';

interface Field {
  field: string;
  label: string;
  type: string;
  operators: string[];
  options: Option[];
}
interface Condition { field: string; operator: string; values: string[] }
interface Rule {
  id?: string;
  version?: number;
  name: string;
  description?: string;
  priority: number;
  enabled: boolean;
  archived: boolean;
  mode:'ALL' | 'ANY';
  conditions: Condition[];
  strategy:'DIRECT' | 'ROUND_ROBIN' | 'TEAM_QUEUE' | 'UNASSIGNED';
  teamId?: string | null;
  membershipId?: string | null;
  pool?: string[];
  fallbackTeamId?: string | null;
  updatedAt?: string;
  updatedBy?: string;
}
interface Preview {
  evaluated: {name:string; matched:boolean; conditions:{field:string; matched:boolean}[]}[];
  matchedRule: string | null;
  strategy: string;
  eligible: string[];
  target: string;
  fallback: boolean;
  reason: string;
  explanation: string;
}
interface Decision {leadId:string; title:string; summary:string; occurredAt:string}

export const operatorNames: Record<string,string> = {
  EQUALS:'equals', NOT_EQUALS:'does not equal', CONTAINS:'contains', STARTS_WITH:'starts with',
  IN:'is one of', NOT_IN:'is not one of', GT:'is greater than', LT:'is less than',
  BETWEEN:'is between', EMPTY:'is empty', NOT_EMPTY:'is not empty'
};

@Component({
  selector:'app-routing-settings',
  imports:[FormsModule, RouterLink, OptionPickerComponent, WorkspaceDatePipe],
  templateUrl:'./routing-settings.component.html',
  styleUrl:'./routing-settings.component.scss'
})
export class RoutingSettingsComponent implements OnInit {
  private readonly api = inject(WorkspaceApi);
  private readonly destroy = inject(DestroyRef);
  private readonly session = inject(SessionService);
  readonly settings = input.required<Settings>();
  readonly canManage = this.session.can('MANAGE_ROUTING');
  readonly canPreview = this.session.can('PREVIEW_ROUTING');
  readonly canView = this.session.can('VIEW_ROUTING_HISTORY') && this.session.can('VIEW_SALES_DATA');
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly rules = signal<Rule[]>([]);
  readonly editing = signal<Rule | null>(null);
  readonly versions = signal<Rule[] | null>(null);
  readonly history = signal<Decision[] | null>(null);
  readonly output = signal<Preview | null>(null);
  readonly label = label;
  readonly operators = operatorNames;
  readonly strategies = [
    {id:'DIRECT',name:'Direct assignment'}, {id:'TEAM_QUEUE',name:'Team queue'},
    {id:'ROUND_ROBIN',name:'Round-robin'}, {id:'UNASSIGNED',name:'Unassigned queue'}
  ];
  readonly steps = ['Rule information','Conditions','Assignment strategy','Fallback queue','Preview and confirm'];
  fields: Field[] = [];
  reps: Option[] = [];
  sample: Record<string, string|string[]> = {};
  testing = false;
  step = 0;
  poolMode = false;
  dragged = -1;
  loaded = false;

  ngOnInit() {
    this.reps = this.settings().members.filter(m => m.status === 'ACTIVE' &&
      ['SALES_REPRESENTATIVE','SALES_MANAGER'].includes(m.role)).map(m => ({
        id:m.id, name:m.name, detail:label(m.role) + (m.paused && (!m.until || Date.parse(m.until) > Date.now()) ? ' · Paused' : '')
      }));
    if (this.canManage || this.canPreview) this.load();
    else if (this.canView) this.showHistory();
  }

  canLeave() {
    return !this.busy() && (!this.editing() || confirm('Discard unsaved rule changes?'));
  }

  private request<T>(request: Observable<T>, next: (result:T) => void) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    request.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => { this.busy.set(false); next(result); },
      error: e => { this.busy.set(false); this.error.set(errorMessage(e)); }
    });
  }

  load() {
    this.request(forkJoin({
      rules:this.api.get<Rule[]>('routing/rules'), fields:this.api.get<Field[]>('routing/fields')
    }), result => {
      this.rules.set(result.rules);
      this.fields = result.fields;
      this.loaded = true;
    });
  }
  showVersions(rule: Rule) {
    this.request(this.api.get<Rule[]>('routing/rules/' + rule.id + '/versions'), versions => this.versions.set(versions));
  }
  showHistory() {
    this.request(this.api.get<Decision[]>('routing/history'), rows => this.history.set(rows));
  }

  edit(rule?: Rule, duplicate = false) {
    this.reset();
    const draft: Rule = rule ? structuredClone(rule) : {priority:this.rules().length + 1,name:'',description:'',
      archived:false, enabled:false, mode:'ALL', conditions:[],strategy:'TEAM_QUEUE'};
    if (duplicate) {
      delete draft.id;
      delete draft.version;
      draft.priority = this.rules().length + 1;
      draft.enabled = false;
      draft.name += ' (copy)';
    }
    this.poolMode = !!draft.pool?.length;
    this.editing.set(draft);
  }
  reset() {
    this.testing = false;
    this.editing.set(null);
    this.history.set(null);
    this.versions.set(null);
    this.error.set('');
    this.notice.set('');
    this.output.set(null);
    this.sample = {};
    this.step = 0;
  }
  back() {
    if (this.canLeave()) this.reset();
  }
  reorder(from: number, to: number) {
    this.dragged = -1;
    const order = [...this.rules()];
    if (from === to || from < 0 || from >= order.length || to < 0 || to >= order.length || !this.canManage) return;
    order.splice(to,0,...order.splice(from,1));
    this.request(this.api.post<Rule[]>('routing/order', order.map(({id,version}) => ({id,version}))), rules => {
      this.rules.set(rules);
      this.notice.set('Priorities saved.');
    });
  }

  field(key: string) { return this.fields.find(f => f.field === key); }
  name(id: string | null | undefined, options: Option[], fallback = 'Workspace queue') {
    return id ? options.find(option => option.id === id)?.name || 'Unavailable' : fallback;
  }
  target(rule: Rule) {
    const s = this.settings();
    if (rule.strategy === 'DIRECT') return this.name(rule.membershipId,s.members,'Choose a representative');
    if (rule.pool?.length) return rule.pool.map(id => this.name(id,s.members)).join(', ');
    return this.name(rule.teamId, s.teams);
  }
  fallback(rule: Rule) {
    return this.name(rule.fallbackTeamId || this.settings().fallbackTeamId, this.settings().teams);
  }
  summary(rule: Rule) {
    return rule.conditions.map(c => {
      const field = this.field(c.field);
      if (!field) return 'Unavailable field';
      const values = c.values.map(v => field.type === 'SELECT' ? this.name(v,field.options,'') : v);
      return [field.label,operatorNames[c.operator],values.join(c.operator === 'BETWEEN' ? ' and ' : ', ')].join(' ').trim();
    }).join(rule.mode === 'ALL' ? ' and ' : ' or ') || 'All leads';
  }
  resetTarget(rule: Rule) {
    rule.membershipId = null;
    rule.teamId = null;
    rule.pool = [];
  }
  addMember(rule: Rule, member: string | null) {
    if (member && !rule.pool?.includes(member)) rule.pool = [...(rule.pool ?? []),member];
  }
  addCondition(rule: Rule) {
    rule.conditions.push({field:'',operator:'',values:[]});
  }
  changeField(c: Condition, key: string) {
    c.field = key;
    this.changeOperator(c,this.field(key)?.operators[0] ?? '');
  }
  changeOperator(c: Condition, op: string) {
    c.operator = op;
    c.values = ['EMPTY','NOT_EMPTY'].includes(op) ? [] : op === 'BETWEEN' ? ['',''] : [''];
  }
  inputType(field: Field) {
    return field.type === 'NUMBER' ? 'number' : field.type === 'DATE' ? 'date' : 'text';
  }
  multiple(op: string) { return ['IN','NOT_IN'].includes(op); }
  validStep(rule: Rule) {
    if (this.step === 0 && (!rule.name.trim() || !Number.isInteger(rule.priority) || rule.priority < 1)) {
      return 'Enter a rule name and a positive whole-number priority.';
    }
    if (this.step === 1 && rule.conditions.some(c => !this.field(c.field) || !c.operator ||
      c.values.some(v => v == null || !String(v).trim()))) return 'Complete or remove each condition.';
    if (this.step === 2 && ((rule.strategy === 'DIRECT' && !rule.membershipId) ||
        (rule.strategy === 'TEAM_QUEUE' && !rule.teamId) ||
        (rule.strategy === 'ROUND_ROBIN' && !rule.teamId && !rule.pool?.length))) {
      return 'Choose an assignment target.';
    }
    return '';
  }

  advance(rule: Rule) {
    this.error.set(this.validStep(rule));
    if (this.error()) return;
    this.step++;
    this.output.set(null);
  }
  payload(rule: Rule) {
    const {id,version,priority,name,description,enabled,mode,strategy,teamId,membershipId,pool,fallbackTeamId,archived} = rule;
    const conditions = rule.conditions.map(c => ({...c,values:c.values.map(v => String(v).trim())}));
    return {id,version,priority,name:name.trim(),description,enabled,mode,strategy,teamId,membershipId,pool,
      fallbackTeamId,archived,conditions};
  }
  save(rule: Rule, action: 'archive'|'toggle'|'save' = 'save') {
    if (!this.canManage || this.busy()) return;
    const body = this.payload(rule);
    if (action === 'archive') {
      if (!confirm('Archive ' + rule.name + '? Future leads will skip it.')) return;
      body.archived = true;
      body.enabled = false;
    }
    if (action === 'toggle') body.enabled = !body.enabled;
    if (body.enabled && !confirm('Activate this rule for future leads when automatic routing is on?')) return;
    this.request(this.api.post<Rule>('routing/rules', body), () => {
      this.reset();
      this.loaded = false;
      this.load();
      this.notice.set('Routing rule saved.');
    });
  }
  preview() {
    if (!this.canPreview || this.busy()) return;
    this.output.set(null);
    const draft = this.editing();
    const input = Object.fromEntries(Object.entries(this.sample).filter(([,v]) => v != null && String(v).trim())
      .map(([k,v]) => [k, Array.isArray(v) ? v : String(v)]));
    this.request(this.api.post<Preview>('routing/preview', {input, draft:draft ? this.payload(draft) : undefined}),
      preview => this.output.set(preview));
  }
}
