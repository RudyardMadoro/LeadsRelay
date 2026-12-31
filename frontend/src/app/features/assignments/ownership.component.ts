import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { catchError, EMPTY, Observable, Subject, switchMap, timer } from 'rxjs';
import { FeatureGateComponent } from '../billing/feature-gate.component';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { Lead } from '../leads/lead.models';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { Assignee, dueLabel, WorkTask } from '../tasks/work.models';
import { AssignmentApi, Representative } from './assignment-api.service';

type Action = 'owner' | 'collaborators' | 'transfer' | 'remove';

export function futureAssignees(lead: Lead, next: Assignee | undefined, retain: boolean) {
  const options: Assignee[] = lead.collaborators.filter(person => person.membershipId !== next?.membershipId);
  if (next) options.unshift(next);
  if (retain && lead.primaryOwner) options.push(lead.primaryOwner);
  return options;
}

@Component({
  selector: 'app-ownership',
  imports: [FeatureGateComponent, AvatarComponent, ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './ownership.component.html'
})
export class OwnershipComponent {
  private readonly api = inject(AssignmentApi);
  private readonly leads = inject(LeadApi);
  private readonly destroy = inject(DestroyRef);
  private readonly lookup = new Subject<string | null>();
  private readonly session = inject(SessionService);
  readonly lead = input.required<Lead>();
  readonly tasks = input.required<readonly WorkTask[] | null>();
  readonly changed = output<Lead>();
  get multiRep() {return this.session.membership?.()?.billing?.features['MULTI_REP_ASSIGNMENT']!==0;}
  readonly manager = this.session.can('MANAGE_SALES');
  readonly mode = signal<Action | null>(null);
  readonly headings = {owner: 'Assign owner', collaborators: 'Add collaborator', transfer: 'Transfer ownership', remove: 'Remove collaborator'};
  readonly search = new FormControl('', {nonNullable: true});
  readonly form = new FormGroup({
    target: new FormControl('', {nonNullable: true, validators: [Validators.required]}),
    retain: new FormControl(true, {nonNullable: true}),
    reason: new FormControl('', {nonNullable: true, validators: [Validators.maxLength(1000)]})
  });
  readonly reps = signal<Representative[]>([]);
  readonly loading = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly conflict = signal('');
  readonly dueLabel = dueLabel;
  removing?: Assignee;
  snapshot!: Lead;
  openTasks: WorkTask[] = [];
  changes = new Map<string, string>();

  constructor() {
    this.search.valueChanges.pipe(takeUntilDestroyed()).subscribe(query => this.lookup.next(query));
    this.lookup.pipe(
      switchMap(query => {
        this.clearSelection();
        this.reps.set([]);
        this.loading.set(query !== null);
        if (query === null) return EMPTY;
        this.error.set('');
        return timer(query ? 260 : 0).pipe(
          switchMap(() => this.api.eligible(this.snapshot.id, query)),
          catchError(err => {
            this.loading.set(false);
            this.error.set(errorMessage(err));
            return EMPTY;
          })
        );
      }),
      takeUntilDestroyed()
    ).subscribe(people => {
      this.loading.set(false);
      this.reps.set(people.filter(person =>
        person.membershipId !== this.snapshot.primaryOwner?.membershipId &&
        (this.mode() !== 'collaborators' || !this.snapshot.collaborators.some(c => c.membershipId === person.membershipId))
      ));
    });
  }

  get assignees() {
    const {target, retain} = this.form.getRawValue();
    return futureAssignees(this.snapshot, this.reps().find(person => person.membershipId === target), retain);
  }

  open(mode: Action, removing?: Assignee) {
    this.error.set('');
    this.conflict.set('');
    this.snapshot = this.lead();
    this.openTasks = this.tasks()?.filter(t => t.status === 'OPEN') ?? [];
    this.removing = removing;
    this.mode.set(mode);
    this.form.reset({retain:this.multiRep});
    this.search.reset('', {emitEvent: false});
    if (!removing) this.lookup.next('');
  }

  close() {
    this.lookup.next(null);
    this.mode.set(null);
  }

  clearSelection() {
    this.form.controls.target.reset();
    this.changes.clear();
  }

  submit(mode: Action) {
    if (this.saving() || !this.manager) return;
    if (mode === 'remove' && this.removing) {
      this.save(this.api.remove(this.snapshot, this.removing));
      return;
    }
    const {target, reason, retain} = this.form.getRawValue();
    if (this.form.invalid || mode === 'remove') return;
    if (mode !== 'transfer') {
      this.save(this.api.assign(this.snapshot, mode, target));
      return;
    }
    if (!reason.trim()) return;
    const taskReassignments = this.openTasks.flatMap(task => {
      const membershipId = this.changes.get(task.id);
      return membershipId ? [{taskId: task.id, membershipId, version: task.version}] : [];
    });
    this.save(this.api.transfer(this.snapshot, {
      membershipId: target, reason: reason.trim(), retainPreviousAsCollaborator: retain, taskReassignments
    }));
  }

  private save(request: Observable<Lead>) {
    this.saving.set(true);
    this.error.set('');
    request.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: lead => {
        this.saving.set(false);
        this.close();
        this.changed.emit(lead);
      },
      error: err => {
        this.saving.set(false);
        if (err instanceof HttpErrorResponse && err.status === 409) {
          this.close();
          this.conflict.set(errorMessage(err));
          this.leads.detail(this.snapshot.id).pipe(takeUntilDestroyed(this.destroy)).subscribe({
            next: lead => this.changed.emit(lead),
            error: failure => this.conflict.set(errorMessage(failure))
          });
        } else {
          this.error.set(errorMessage(err));
        }
      }
    });
  }
}
