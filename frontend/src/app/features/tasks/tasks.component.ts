import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { catchError, EMPTY, startWith, Subject, switchMap } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { TaskListComponent } from './task-list.component';
import { WorkApi } from './work-api.service';
import { isFollowUp, matchesState, WorkTask } from './work.models';

const states = [
  {value: 'open', label: 'Open'},
  {value: 'overdue', label: 'Overdue'},
  {value: 'today', label: 'Due today'},
  {value: 'upcoming', label: 'Upcoming'},
  {value: 'completed', label: 'Completed'},
  {value: 'cancelled', label: 'Cancelled'},
  {value: 'all', label: 'All'}
];

@Component({
  selector: 'app-tasks',
  imports: [RouterLink, TaskListComponent],
  templateUrl: './tasks.component.html',
  styleUrl: './tasks.component.scss'
})
export class TasksComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly api = inject(WorkApi);
  private readonly params = toSignal(this.route.queryParamMap);
  readonly followUps = this.route.snapshot.routeConfig?.path === 'follow-ups';
  readonly states = states;
  readonly selected = computed(() => {
    const state = this.params()?.get('state');
    return states.find(item => item.value === state)?.value ?? 'open';
  });
  readonly error = signal('');
  readonly reload = new Subject<void>();
  readonly tasks = signal<WorkTask[] | null>(null);
  readonly visible = computed(() => {
    const state = this.selected();
    const now = new Date();
    return this.tasks()?.filter(task =>
      (!this.followUps || isFollowUp(task)) && matchesState(task, state, now)
    ) ?? [];
  });

  constructor() {
    this.reload.pipe(
      startWith(null),
      switchMap(() => {
        this.tasks.set(null);
        this.error.set('');
        return this.api.mine().pipe(catchError(err => {
          this.error.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(tasks => this.tasks.set(tasks));
  }
}
