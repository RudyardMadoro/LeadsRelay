import { Component, DestroyRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage, WorkspaceApi } from '../../core/workspace/workspace-api';
import { AvatarComponent, label } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { OptionPickerComponent } from '../../shared/components/option-picker.component';
import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { requestId } from '../../shared/utilities/request-id';
import { channels } from '../leads/lead.models';
import { workspaceDateTime } from '../tasks/work.models';
import { ServicesSettingsComponent } from './services-settings.component';
import { FieldsSettingsComponent } from './fields-settings.component';
import { PipelinesSettingsComponent } from './pipelines-settings.component';
import { RoutingSettingsComponent } from './routing-settings.component';
import { Settings, SettingsMember } from './settings.models';

interface Change {
  actor: string;
  type: string;
  version: number;
  occurredAt: string;
  before: unknown;
  after: unknown;
}

// Convert wall time in the workspace zone, accounting for transitions on the selected date.
export function zonedInstant(local: string, zone: string) {
  const desired = Date.parse(local + 'Z');
  if (!Number.isFinite(desired)) return null;
  let instant = desired;
  for (let attempt = 0; attempt < 4; attempt++) {
    const observed = Date.parse(workspaceDateTime(new Date(instant), zone) + 'Z');
    if (observed === desired) return new Date(instant).toISOString();
    instant += desired - observed;
  }
  return null;
}

@Component({
  selector: 'app-settings',
  imports: [FormsModule, RouterLink, WorkDialogComponent, WorkspaceDatePipe, OptionPickerComponent, AvatarComponent,
    ServicesSettingsComponent, PipelinesSettingsComponent, FieldsSettingsComponent, RoutingSettingsComponent],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.scss',
  host: {'(window:beforeunload)': 'beforeUnload($event)'}
})
export class SettingsComponent {
  private readonly api = inject(WorkspaceApi);
  private readonly destroy = inject(DestroyRef);
  private readonly routing = viewChild(RoutingSettingsComponent);
  private readonly pipelines = viewChild(PipelinesSettingsComponent);
  private readonly services = viewChild(ServicesSettingsComponent);
  private readonly fields = viewChild(FieldsSettingsComponent);
  readonly session = inject(SessionService);
  readonly required:Record<string,string>={pipeline:'CUSTOM_PIPELINES',fields:'CUSTOM_FIELDS',routing:'AUTOMATIC_ROUTING'};
  locked(tab:string) {return this.session.membership()?.billing?.features[this.required[tab]]===0;}
  readonly canManage = this.session.can('MANAGE_CONFIGURATION');
  readonly label = label;
  readonly channels = channels.filter(c => !['MANUAL','META'].includes(c.id));
  readonly tabs = [
    {key:'general', name:'General'},
    {key:'team', name:'Teams and members', show:this.session.can('MANAGE_TEAMS') || this.session.can('MANAGE_USERS')},
    {key:'service', name:'Services', show:this.canManage},
    {key:'fields', name:'Custom fields', show:this.session.can('MANAGE_FIELDS')},
    {key:'pipeline', name:'Pipelines', show:this.session.can('MANAGE_PIPELINES')},
    {key:'routing', name:'Assignment and routing', show:['MANAGE_ROUTING','PREVIEW_ROUTING','VIEW_ROUTING_HISTORY'].some(p => this.session.can(p))},
    {key:'availability', name:'Representative availability', show:this.session.can('MANAGE_AVAILABILITY')},
    {key:'reminders', name:'Reminders and escalations', show:this.canManage},
    {key:'channels', name:'Communication channels'},
    {key:'history', name:'Configuration history', show:this.session.can('VIEW_AUDIT')}
  ].filter(tab => tab.show !== false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly history = signal<Change[] | null>(null);
  readonly data = signal<Settings | null>(null);
  tab = 'general';
  original = '';
  member: SettingsMember | null = null;
  pauseUntil = '';
  memberError = '';
  search = '';

  constructor() { this.load(); }

  private accept(data: Settings) {
    this.data.set(data);
    this.original = JSON.stringify(data);
    this.member = null;
    this.saving.set(false);
    this.session.updateWorkspace(data.name, data.timezone);
  }

  load() {
    this.error.set('');
    this.data.set(null);
    this.api.get<Settings>('settings').pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: data => this.accept(data),
      error: e => this.error.set(errorMessage(e))
    });
  }

  get dirty() { return !!this.data() && this.original !== JSON.stringify(this.data()); }

  beforeUnload(event: BeforeUnloadEvent) {
    if (this.dirty || this.member || this.saving() || this.routing()?.editing()
        || this.pipelines()?.dirty || this.fields()?.dirty || this.services()?.dirty) event.preventDefault();
  }

  canLeave() {
    if (!this.session.me()) return true;
    if (this.saving()) return false;
    if (this.dirty || this.member) return confirm('Discard unsaved workspace changes?');
    const child = this.routing() || this.services() || this.fields() || this.pipelines();
    return !child || child.canLeave();
  }

  select(key: string) {
    if (this.tab === key || !this.canLeave()) return;
    const refresh = ['service','fields','pipeline'].includes(this.tab);
    this.tab = key;
    this.error.set('');
    this.notice.set('');
    this.member = null;
    if (refresh) this.load();
    else if (this.dirty) this.data.set(JSON.parse(this.original));
    if (key === 'history') this.loadHistory();
  }

  loadHistory() {
    this.history.set(null);
    this.error.set('');
    this.api.get<Change[]>('settings/history').pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: rows => this.history.set(rows),
      error: e => this.error.set(errorMessage(e))
    });
  }

  describe(value: unknown) {
    const data = this.data()!;
    const labels = [...data.teams, ...data.members, ...data.services, ...data.pipelines];
    const format = (v: unknown): string => {
      if (v == null) return '—';
      if (Array.isArray(v)) return v.map(format).join(', ') || 'None';
      if (typeof v === 'object') return Object.entries(v).filter(([k]) => k !== 'id')
        .map(([k,x]) => label(k.replace(/([a-z])([A-Z])/g, '$1 $2')) + ' · ' + format(x)).join('\n');
      return String(v).replace(/[0-9a-f]{8}-[0-9a-f-]{27,}/gi, id => labels.find(item => item.id === id)?.name || 'Record');
    };
    return format(value);
  }

  toggleChannel(id: string) {
    const data = this.data()!;
    data.enabledChannels = data.enabledChannels.includes(id)
      ? data.enabledChannels.filter(c => c !== id) : [...data.enabledChannels, id];
  }

  addReminder() {
    this.data()!.reminders.push({id: requestId(), kind:'UNASSIGNED', minutes:15, recipient:'MANAGERS',
      teamId:null, memberId:null, enabled:true});
  }

  paused(person: SettingsMember) {
    return person.paused && (!person.until || Date.parse(person.until) > Date.now());
  }
  edit(person: SettingsMember) {
    this.member = {...person, paused:this.paused(person)};
    this.pauseUntil = person.until && this.member.paused
      ? workspaceDateTime(new Date(person.until), this.data()!.timezone).slice(0,16) : '';
    this.memberError = '';
  }
  saveMember(member: SettingsMember) {
    if (this.saving() || !member.canManage) return;
    const until = member.paused && this.pauseUntil ? zonedInstant(this.pauseUntil, this.data()!.timezone) : null;
    if (member.paused && this.pauseUntil && (!until || Date.parse(until) <= Date.now())) {
      this.memberError = 'Select a valid future time in the workspace timezone.';
      return;
    }
    const {id, version, paused} = member;
    this.saving.set(true);
    this.api.post<Settings>('settings/availability', {id,version,paused,until,reason:paused ? member.reason : null})
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: result => {
          this.accept(result);
          this.notice.set('Availability updated for ' + member.name + '.');
        },
        error: e => { this.memberError = errorMessage(e); this.saving.set(false); }
      });
  }

  save(data: Settings) {
    if (this.saving() || !this.canManage) return;
    this.error.set('');
    this.notice.set('');
    const {name,timezone,version,defaultPipelineId,intakeTeamId,fallbackTeamId,automaticRouting,manualClaiming,
      reopenPolicy,enabledChannels,reminders} = data;
    const currency = data.currency.toUpperCase().trim();
    if (!name.trim() || !data.timezones.includes(timezone) || !/^[A-Z]{3}$/.test(currency) || !defaultPipelineId) {
      this.error.set('Enter a business name, listed timezone, three-letter currency and default pipeline.');
      return;
    }
    if (reminders.some(r => !Number.isInteger(r.minutes) || r.minutes < 1 || (r.recipient === 'MEMBER' && !r.memberId))) {
      this.error.set('Each reminder needs a positive whole number of minutes and a recipient.');
      return;
    }
    if (automaticRouting && !JSON.parse(this.original).automaticRouting &&
      !confirm('Enable automatic routing for new leads? Existing assignments will stay unchanged.')) return;
    this.saving.set(true);
    this.api.post<Settings>('settings', {name:name.trim(),timezone,currency,version,defaultPipelineId,intakeTeamId,
      fallbackTeamId,automaticRouting,manualClaiming,reopenPolicy,enabledChannels,reminders})
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: result => { this.accept(result); this.notice.set('Workspace settings saved.'); },
        error: e => { this.error.set(errorMessage(e)); this.saving.set(false); }
      });
  }
}
