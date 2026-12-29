import { Component, computed, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { label, StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { AdminApi, Team } from './admin-api.service';
import { adminAction } from './admin-action';

@Component({
  selector: 'app-teams',
  imports: [ReactiveFormsModule, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './teams.component.html'
})
export class TeamsComponent {
  private readonly api = inject(AdminApi);
  readonly canAssign = inject(SessionService).can('MANAGE_USERS');
  readonly action = adminAction();
  readonly label = label;
  readonly message = errorMessage;
  readonly teams = rxResource({stream: () => this.api.teams()});
  readonly selected = signal<Team | null>(null);
  readonly mode = signal<'create'|'rename'|'archive'|'assign'|null>(null);
  readonly name = new FormControl('', {nonNullable:true, validators:[Validators.required, Validators.maxLength(200)]});
  readonly form = new FormGroup({name: this.name});
  readonly manager = signal(false);
  readonly search = signal('');
  readonly people = rxResource({
    params: () => this.canAssign && this.mode() === 'assign' ? true : undefined,
    stream: () => this.api.members()
  });
  readonly options = computed(() => (this.people.value() ?? []).filter(person =>
    (this.assigned(this.selected(), person.membershipId) || (person.status === 'ACTIVE' && (!this.manager() || person.role === 'SALES_MANAGER')))
    && (person.displayName + ' ' + person.email).toLowerCase().includes(this.search())));

  open(mode: 'create'|'rename'|'archive'|'assign', team: Team | null = null) {
    this.action.clear();
    this.selected.set(team);
    this.mode.set(mode);
    this.name.reset(team?.name ?? '');
    this.search.set('');
    this.manager.set(false);
  }

  save() {
    const name = this.name.value.trim();
    if (!name || this.name.invalid) return;
    this.action.run(this.api.saveTeam(name, this.selected()), 'Team saved.', () => this.refresh());
  }

  archive(team: Team, reason: string) {
    this.action.run(this.api.archive(team,reason), 'Team archived.', () => this.refresh());
  }

  assigned(team: Team | null, id: string) {
    return (this.manager() ? team?.managerIds : team?.memberIds)?.includes(id) ?? false;
  }

  remove(team: Team, id: string) {
    if (!confirm('Remove this team assignment? Existing lead and task assignments will remain in place.')) return;
    this.action.run(this.api.removeFromTeam(team,id,this.manager()), 'Team assignment removed.', () => this.refresh());
  }

  assign(team: Team, id: string) {
    this.action.run(this.api.assign(team,id,this.manager()), 'Team assignment saved.', () => this.refresh());
  }

  private refresh() {
    this.mode.set(null);
    this.teams.reload();
  }
}
