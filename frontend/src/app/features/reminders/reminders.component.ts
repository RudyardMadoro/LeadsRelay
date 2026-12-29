import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { Reminder, RemindersService } from './reminders.service';

@Component({
  selector: 'app-reminders',
  imports: [WorkspaceDatePipe, StatusBadgeComponent],
  templateUrl: './reminders.component.html',
  styleUrl: './reminders.component.scss'
})
export class RemindersComponent {
  private readonly router = inject(Router);
  private readonly destroy = inject(DestroyRef);
  readonly store = inject(RemindersService);
  readonly unreadOnly = signal(false);
  readonly reading = signal('');
  readonly error = signal('');
  readonly reminders = computed(() => this.store.items().filter(item => !this.unreadOnly() || !item.readAt));

  constructor() {
    this.store.onListOpened();
  }

  open(item: Reminder) {
    if (this.reading()) return;
    const go = (id: string) => this.router.navigate(['/leads', id], item.taskId ? {fragment: 'tasks'} : {});
    if (item.readAt) {
      void go(item.leadId);
      return;
    }
    this.error.set('');
    this.reading.set(item.id);
    this.store.read(item).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: response => {
        this.reading.set('');
        void go(response.leadId);
      },
      error: err => {
        this.reading.set('');
        this.error.set(errorMessage(err));
        this.store.refresh();
      }
    });
  }
}
