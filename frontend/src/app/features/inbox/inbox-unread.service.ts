import { computed, effect, inject, Injectable, NgZone, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { interval } from 'rxjs';
import { billingAllows } from '../../core/permissions/navigation';
import { SessionService } from '../../core/authentication/session.service';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

// The signed-in layout owns one counter across desktop and mobile navigation.
@Injectable()
export class InboxUnread {
  private readonly api = inject(WorkspaceApi);
  private readonly session = inject(SessionService);
  private readonly revision = signal(0);
  private readonly available = computed(() => this.session.can('VIEW_SALES_DATA')
    && billingAllows(this.session.membership(), 'SHARED_INBOX'));
  private readonly data = signal<{workspace: string; unreadCount: number} | null>(null);
  readonly unread = computed(() => {
    const data = this.data();
    return data && data.workspace === this.session.workspaceId() && this.available()
      ? data.unreadCount : 0;
  });

  constructor() {
    const zone = inject(NgZone);
    zone.runOutsideAngular(() => interval(30000).pipe(takeUntilDestroyed()).subscribe(() => {
      if (!document.hidden) zone.run(() => this.refresh());
    }));
    effect(cleanup => {
      const workspace = this.session.workspaceId();
      this.revision();
      if (!workspace || !this.available()) {
        this.data.set(null);
        return;
      }
      const request = this.api.get<{unreadCount: number}>('inbox/unread').subscribe({
        next: ({unreadCount}) => this.data.set({workspace, unreadCount}),
        error: () => this.data.set(null)
      });
      cleanup(() => request.unsubscribe());
    });
  }

  refresh() {
    this.revision.update(revision => revision + 1);
  }
}
