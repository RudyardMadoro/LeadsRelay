import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { Lead, stageTitle } from '../leads/lead.models';
import { RemindersService } from '../reminders/reminders.service';
import { TaskEditorComponent } from './task-editor.component';
import { WorkApi } from './work-api.service';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { dueLabel, WorkTask } from './work.models';

@Component({
  selector: 'app-task-list',
  imports: [WorkspaceDatePipe, RouterLink, TaskEditorComponent, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './task-list.component.html',
  styleUrl: './task-list.component.scss'
})
export class TaskListComponent {
  private readonly api = inject(WorkApi);
  private readonly reminders = inject(RemindersService);
  private readonly destroy = inject(DestroyRef);
  readonly lead = input<Lead>();
  readonly tasks = input.required<readonly WorkTask[]>();
  readonly zone = input<string>();
  readonly changed = output<void>();
  readonly dueLabel = dueLabel;
  readonly label = stageTitle;
  readonly editing = signal<WorkTask | 'create' | null>(null);
  readonly cancel = signal<WorkTask | null>(null);
  readonly error = signal('');
  readonly saving = signal(false);

  finish(task: WorkTask, action: 'complete' | 'cancel') {
    if (this.saving()) return;
    this.saving.set(true);
    this.error.set('');
    this.api.finish(task, action).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => this.refresh(),
      error: err => {
        this.saving.set(false);
        this.cancel.set(null);
        this.error.set(errorMessage(err));
      }
    });
  }

  refresh() {
    this.saving.set(false);
    this.cancel.set(null);
    this.editing.set(null);
    this.error.set('');
    this.reminders.refresh();
    this.changed.emit();
  }
}
