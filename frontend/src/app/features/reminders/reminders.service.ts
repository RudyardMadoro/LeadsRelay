import { computed, effect, inject, Injectable, signal, untracked } from '@angular/core';
import { tap } from 'rxjs';
import { billingAllows } from '../../core/permissions/navigation';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage, WorkspaceApi } from '../../core/workspace/workspace-api';

export interface Reminder {
  id: string;
  taskId: string | null;
  leadId: string;
  trigger: 'ASSIGNED' | 'UPCOMING' | 'OVERDUE' | 'LEAD_ASSIGNED' | 'UNASSIGNED' | 'FIRST_RESPONSE';
  title: string;
  readAt: string | null;
  createdAt: string;
}

// Provided by the signed-in layout so the header and the list use one request.
@Injectable()
export class RemindersService {
  private readonly api = inject(WorkspaceApi);
  private readonly session = inject(SessionService);
  private readonly revision = signal(0);
  private readonly available = computed(() => this.session.can('VIEW_SALES_DATA')
    && billingAllows(this.session.membership(), 'REMINDERS'));
  private lastFetch = 0;
  private readonly data = signal<{workspace: string; items: Reminder[]} | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly items = computed(() => {
    const current = this.data();
    return current && current.workspace === this.session.workspaceId() && this.available()
      ? current.items : [];
  });
  readonly unread = computed(() => this.items().filter(item => !item.readAt).length);

  constructor() {
    effect(cleanup => {
      const workspace = this.session.workspaceId();
      this.revision();
      this.error.set('');
      if (!workspace || !this.available()) {
        this.data.set(null);
        this.loading.set(false);
        return;
      }
      this.loading.set(true);
      this.lastFetch = Date.now();
      const request = untracked(() => this.api.get<Reminder[]>('reminders').subscribe({
        next: items => {
          this.data.set({workspace, items});
          this.loading.set(false);
        },
        error: err => {
          this.data.set(null);
          this.error.set(errorMessage(err));
          this.loading.set(false);
        }
      }));
      cleanup(() => request.unsubscribe());
    });
  }

  // A direct route load already starts a header request. Revalidate on later visits.
  onListOpened() {
    if (!this.loading() && this.lastFetch && Date.now() - this.lastFetch > 2000) this.refresh();
  }

  refresh() {
    this.revision.update(value => value + 1);
  }

  read(reminder: Reminder) {
    const workspace = this.session.workspaceId();
    return this.api.post<{leadId: string}>(`reminders/${reminder.id}/read`, {}).pipe(tap(() => {
      this.data.update(current => current && current.workspace === workspace ? {
        ...current,
        items: current.items.map(item => item.id === reminder.id ? {...item, readAt: new Date().toISOString()} : item)
      } : current);
    }));
  }
}
