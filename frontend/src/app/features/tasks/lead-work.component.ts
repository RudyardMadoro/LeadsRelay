import { Component, computed, effect, inject, input, output, signal } from '@angular/core';
import { errorMessage } from '../../core/workspace/workspace-api';
import { OwnershipComponent } from '../assignments/ownership.component';
import { Lead } from '../leads/lead.models';
import { RemindersService } from '../reminders/reminders.service';
import { NotesComponent } from './notes.component';
import { TaskListComponent } from './task-list.component';
import { WorkApi } from './work-api.service';
import { dueLabel, WorkTask } from './work.models';

@Component({
  selector: 'app-lead-work',
  imports: [OwnershipComponent, NotesComponent, TaskListComponent],
  templateUrl: './lead-work.component.html',
  styleUrl: './lead-work.component.scss'
})
export class LeadWorkComponent {
  private readonly api = inject(WorkApi);
  private readonly reminders = inject(RemindersService);
  private readonly leadId = computed(() => this.lead().id);
  private readonly revision = signal(0);
  readonly lead = input.required<Lead>();
  readonly ownershipChanged = output<Lead>();
  readonly activityChanged = output<void>();
  readonly tasks = signal<WorkTask[] | null>(null);
  readonly error = signal('');
  readonly dueLabel = dueLabel;
  readonly open = computed(() => this.tasks()?.filter(task => task.status === 'OPEN') ?? []);
  readonly next = computed(() => this.open().find(task => !task.overdue));

  constructor() {
    effect(cleanup => {
      const leadId = this.leadId();
      this.revision();
      this.tasks.set(null);
      this.error.set('');
      const request = this.api.tasks(leadId).subscribe({
        next: tasks => this.tasks.set(tasks),
        error: err => this.error.set(errorMessage(err))
      });
      cleanup(() => request.unsubscribe());
    });
  }

  refreshTasks() {
    this.revision.update(value => value + 1);
  }

  updateOwner(lead: Lead) {
    this.refreshTasks();
    this.reminders.refresh();
    this.ownershipChanged.emit(lead);
  }
}
