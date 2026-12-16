import { DatePipe, TitleCasePipe } from '@angular/common';
import { afterNextRender, Component, computed, DestroyRef, ElementRef, inject, Injector, input, OnInit, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { InboxApi } from './inbox-api.service';
import { InboxComponent } from './inbox.component';
import { describeReferral, Thread } from './inbox.models';
import { LeadContextComponent } from './lead-context.component';
import { ReplyComponent } from './reply.component';

@Component({
  selector: 'app-thread',
  imports: [DatePipe, TitleCasePipe, RouterLink, AvatarComponent, StatusBadgeComponent, ReplyComponent, LeadContextComponent],
  templateUrl: './thread.component.html',
  styleUrl: './thread.component.scss'
})
export class ThreadComponent implements OnInit {
  private readonly api = inject(InboxApi);
  private readonly inbox = inject(InboxComponent);
  private readonly session = inject(SessionService);
  private readonly injector = inject(Injector);
  private readonly destroyRef = inject(DestroyRef);
  private readonly history = viewChild<ElementRef<HTMLElement>>('history');
  private readonly reply = viewChild(ReplyComponent);
  readonly id = input.required<string>();
  readonly thread = signal<Thread | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly contextOpen = signal(false);
  readonly referral = describeReferral;
  readonly attachmentPath = '/api/workspaces/' + encodeURIComponent(this.session.workspaceId()) + '/attachments/';
  readonly messages = computed(() => {
    let previousDay = '';
    return [...(this.thread()?.messages ?? [])].reverse().map(message => {
      const day = new Date(message.occurredAt).toDateString();
      const separator = day !== previousDay;
      previousDay = day;
      return {message, separator};
    });
  });

  ngOnInit() {
    this.load();
  }

  load(older = false) {
    if (this.loading()) return;
    const current = this.thread();
    const page = older && current ? current.page + 1 : 0;
    this.loading.set(true);
    this.error.set('');
    this.api.thread(this.id(), page, current?.size).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: thread => {
        const history = this.history()?.nativeElement;
        const offset = history ? history.scrollHeight - history.scrollTop : 0;
        if (older && current) {
          const merged = new Map([...current.messages, ...thread.messages].map(m => [m.id, m]));
          thread = {...thread, messages: [...merged.values()]};
        } else if (!current || current.messages[0]?.id !== thread.messages[0]?.id) {
          this.markRead();
        }
        this.thread.set(thread);
        this.loading.set(false);
        if (current && !older) this.reply()?.check();
        afterNextRender(() => {
          const el = this.history()?.nativeElement;
          if (el) el.scrollTop = el.scrollHeight - (older ? offset : 0);
        }, {injector: this.injector});
      },
      error: e => {
        if (e.status === 403 || e.status === 404) this.thread.set(null);
        this.error.set(errorMessage(e));
        this.loading.set(false);
      }
    });
  }

  private markRead() {
    this.api.markRead(this.id()).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: () => this.inbox.markRead(this.id()),
      error: () => this.error.set('The read receipt could not be saved.')
    });
  }
}
