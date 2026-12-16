import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { catchError, EMPTY, startWith, switchMap, timer } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { LeadApi } from '../leads/lead-api.service';
import { Lead } from '../leads/lead.models';
import { WorkApi } from './work-api.service';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { Assignee, TaskInput, workspaceDateTime, WorkTask } from './work.models';

@Component({
  selector: 'app-task-editor',
  imports: [ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './task-editor.component.html'
})
export class TaskEditorComponent implements OnInit {
  private readonly api = inject(WorkApi);
  private readonly leads = inject(LeadApi);
  private readonly destroy = inject(DestroyRef);
  readonly lead = input<Lead>();
  readonly task = input<WorkTask>();
  readonly zone = input<string>();
  readonly saved = output<void>();
  readonly closed = output<void>();
  readonly search = new FormControl('', {nonNullable: true});
  readonly leadId = new FormControl('', {nonNullable: true});
  readonly form = new FormGroup({
    title: new FormControl('', {nonNullable: true, validators: [Validators.required, Validators.pattern(/\S/), Validators.maxLength(300)]}),
    taskType: new FormControl('FOLLOW_UP', {nonNullable: true, validators: [Validators.required, Validators.pattern(/\S/), Validators.maxLength(100)]}),
    priority: new FormControl<TaskInput['priority']>('NORMAL', {nonNullable: true}),
    dueLocal: new FormControl('', {nonNullable: true, validators: [Validators.required]}),
    assigneeMembershipId: new FormControl('', {nonNullable: true, validators: [Validators.required]})
  });
  readonly matches = signal<Lead[]>([]);
  readonly people = signal<Assignee[]>([]);
  readonly searching = signal(false);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly saving = signal(false);

  ngOnInit() {
    const task = this.task();
    if (task) {
      this.form.patchValue({
        title: task.title, taskType: task.taskType, priority: task.priority,
        dueLocal: workspaceDateTime(new Date(task.dueAt), task.workspaceTimezone)
      });
    }
    this.leadId.valueChanges.pipe(
      switchMap(id => {
        this.people.set([]);
        this.form.controls.assigneeMembershipId.reset();
        this.error.set('');
        this.loading.set(!!id);
        if (!id) return EMPTY;
        return this.api.assignees(id).pipe(catchError(err => {
          this.loading.set(false);
          this.error.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed(this.destroy)
    ).subscribe(people => {
      this.loading.set(false);
      this.people.set(people);
      const selected = task ? people.find(person => person.membershipId === task.assigneeMembershipId)
        : people.length === 1 ? people[0] : undefined;
      if (selected) this.form.controls.assigneeMembershipId.setValue(selected.membershipId);
    });
    const fixedLead = this.lead()?.id ?? task?.leadId;
    if (fixedLead) {
      this.leadId.setValue(fixedLead);
      return;
    }
    this.search.valueChanges.pipe(
      startWith(''),
      switchMap(search => {
        this.leadId.reset();
        this.matches.set([]);
        this.searching.set(true);
        return timer(search ? 260 : 0).pipe(
          switchMap(() => this.leads.leads({search, size: 20})),
          catchError(err => {
            this.searching.set(false);
            this.error.set(errorMessage(err));
            return EMPTY;
          })
        );
      }),
      takeUntilDestroyed(this.destroy)
    ).subscribe(page => {
      this.searching.set(false);
      this.matches.set(page.items);
    });
  }

  save() {
    if (this.saving() || this.form.invalid || !this.leadId.value) return;
    const input = this.form.getRawValue();
    input.title = input.title.trim();
    input.taskType = input.taskType.trim();
    this.saving.set(true);
    this.error.set('');
    this.api.save(this.leadId.value, input, this.task()).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => this.saved.emit(),
      error: err => {
        this.saving.set(false);
        this.error.set(errorMessage(err));
      }
    });
  }
}
