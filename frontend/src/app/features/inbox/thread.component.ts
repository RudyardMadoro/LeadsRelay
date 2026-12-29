import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { TitleCasePipe } from '@angular/common';
import { afterNextRender, Component, computed, DestroyRef, ElementRef, inject, Injector, input, OnInit, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, label, StatusBadgeComponent } from '../../shared/components/ui';
import { InboxApi } from './inbox-api.service';
import { InboxComponent } from './inbox.component';
import { describeReferral, instagramMediaNotice, instagramPlaceholder, messagePreview, Thread } from './inbox.models';
import { LeadContextComponent } from './lead-context.component';
import { ReplyComponent } from './reply.component';

@Component({
  selector: 'app-thread',
  imports: [WorkspaceDatePipe, TitleCasePipe, RouterLink, AvatarComponent, StatusBadgeComponent, ReplyComponent, LeadContextComponent],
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
  readonly reply = viewChild(ReplyComponent);
  readonly label = label;
  readonly placeholder = instagramPlaceholder;
  readonly mediaNotice = instagramMediaNotice;
  readonly preview = messagePreview;
  readonly failedFiles = signal(new Set<string>());
  readonly references = computed(() => new Map(this.thread()?.messages.map(message => [message.providerMessageId, message])));
  private request?: Subscription;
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
    this.inbox.refreshThread.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.load());
    this.inbox.pollThread.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (this.thread() && this.request?.closed && !this.reply()?.busy()) this.load(false, true);
    });
  }

  mediaFailed(id: string) {
    this.failedFiles.update(files => new Set(files).add(id));
  }

  load(older = false, background = false) {
    this.request?.unsubscribe();
    const current = this.thread();
    const page = older && current ? current.page + 1 : 0;
    if (!background) {
      this.loading.set(true);
      this.error.set('');
    }
    this.request = this.api.thread(this.id(), page, current?.size).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: thread => {
        this.error.set('');
        const history = this.history()?.nativeElement;
        const offset = history ? history.scrollHeight - history.scrollTop : 0;
        const changed = !current || current.total !== thread.total || current.messages[0]?.id !== thread.messages[0]?.id;
        if (older && current) {
          const merged = new Map([...current.messages, ...thread.messages].map(m => [m.id, m]));
          thread = {...thread, messages: [...merged.values()]};
        } else {
          if (background && current?.page && current.leadId === thread.leadId) {
            const fresh = new Set(thread.messages.map(message => message.id));
            const olderMessages = current.messages.filter(message => !fresh.has(message.id));
            thread = {...thread, page: current.page, messages: [...thread.messages, ...olderMessages]};
          }
          if (changed) this.markRead();
          this.inbox.showThread(thread);
        }
        this.thread.set(thread);
        this.loading.set(false);
        const rules = this.reply()?.eligibility();
        const expired = rules?.windowOpen && rules.windowExpiresAt && Date.parse(rules.windowExpiresAt) <= Date.now();
        const deliveryChanged = thread.messages[0]?.deliveryState !== current?.messages[0]?.deliveryState;
        const accessChanged = thread.owner !== current?.owner || thread.stage !== current?.stage || thread.leadId !== current?.leadId;
        if (current && !older && (!background || changed || deliveryChanged || expired || accessChanged || !rules)) this.reply()?.check();
        if (background && (!changed || (history && offset > history.clientHeight + 60))) return;
        afterNextRender(() => {
          const el = this.history()?.nativeElement;
          if (el) el.scrollTop = el.scrollHeight - (older ? offset : 0);
        }, {injector: this.injector});
      },
      error: e => {
        if (e.status === 403 || e.status === 404) {
          this.thread.set(null);
          this.inbox.hideThread(this.id());
        }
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
