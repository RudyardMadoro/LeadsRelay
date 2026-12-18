import { DatePipe, TitleCasePipe } from '@angular/common';
import { Component, computed, DestroyRef, inject, NgZone, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { distinctUntilChanged, filter, interval, map, Subject, Subscription } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { ConversationLauncherComponent } from './conversation-launcher.component';
import { InboxApi } from './inbox-api.service';
import { ConversationSummary, InboxView, Thread } from './inbox.models';

@Component({
  selector: 'app-inbox',
  imports: [RouterLink, RouterOutlet, DatePipe, TitleCasePipe, AvatarComponent, ConversationLauncherComponent],
  templateUrl: './inbox.component.html',
  styleUrl: './inbox.component.scss'
})
export class InboxComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly api = inject(InboxApi);
  private readonly destroyRef = inject(DestroyRef);
  private request?: Subscription;
  private nextPage = 0;
  private readonly readIds = new Set<string>();
  private readonly active = signal<ConversationSummary | null>(null);
  readonly refreshThread = new Subject<void>();
  readonly pollThread = new Subject<void>();
  readonly views = [
    {id: 'TEAM', name: 'Team'},
    {id: 'MINE', name: 'Mine'},
    {id: 'UNASSIGNED', name: 'Unassigned'}
  ];
  readonly view = signal<InboxView>('TEAM');
  readonly channel = signal('');
  readonly search = signal('');
  readonly loading = signal(false);
  readonly error = signal('');
  readonly selected = toSignal(inject(Router).events.pipe(
    filter(event => event instanceof NavigationEnd),
    map(() => this.route.snapshot.firstChild?.paramMap.get('id') || '')
  ), {initialValue: this.route.snapshot.firstChild?.paramMap.get('id') || ''});
  readonly conversations = signal<ConversationSummary[]>([]);
  readonly total = signal(0);
  readonly more = signal(false);
  readonly filtered = computed(() => {
    const term = this.search().trim().toLowerCase();
    const matches = this.conversations().filter(item => (!this.channel() || item.channel === this.channel()) &&
      (!term || [item.customer, item.owner, item.leadTitle, item.receivingNumber]
        .some(field => field?.toLowerCase().includes(term))));
    // A deep link can be outside the current filter or first page. Pin a row
    // only after the thread request itself has passed authorisation.
    const active = this.active();
    return active && active.id === this.selected() && !matches.some(row => row.id === active.id)
      ? [active, ...matches] : matches;
  });

  constructor() {
    const zone = inject(NgZone);
    zone.runOutsideAngular(() => interval(10000).pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (!document.hidden) zone.run(() => {
        if (!this.loading() && this.request?.closed) this.load(false, true);
        this.pollThread.next();
      });
    }));
    this.route.queryParamMap.pipe(
      map(params => ({view: params.get('view'), channel: params.get('channel')})),
      distinctUntilChanged((a,b) => a.view === b.view && a.channel === b.channel),
      takeUntilDestroyed()
    ).subscribe(({view, channel}) => {
      this.channel.set(channel === 'WHATSAPP' ? channel : '');
      const next = view === 'MINE' || view === 'UNASSIGNED' ? view : 'TEAM';
      if (this.request && this.view() === next) return;
      this.view.set(next);
      this.load();
    });
  }

  openConversation(id: string) {
    this.search.set('');
    // Navigating away from Mine/Unassigned triggers a fresh team request.
    if (this.view() === 'TEAM') this.load();
    if (this.selected() === id) this.refreshThread.next();
  }

  showThread(thread: Thread) {
    const {id, customer, channel, owner, receivingNumber, leadId, leadTitle, linkState, linkReason} = thread;
    const latest = thread.messages[0];
    const summary = {id, customer, channel, owner, receivingNumber, leadId, leadTitle, linkState, linkReason,
      latestActivityAt: latest?.occurredAt, preview: latest?.body?.slice(0, 160), unread: false};
    this.active.set(summary);
    this.conversations.update(rows => {
      const current = rows.find(row => row.id === id);
      if (!current) return rows;
      const updated = {...current, ...summary, unread: current.unread};
      return current.latestActivityAt !== summary.latestActivityAt
        ? [updated, ...rows.filter(row => row.id !== id)]
        : rows.map(row => row.id === id ? updated : row);
    });
  }

  hideThread(id: string) {
    this.active.set(null);
    this.conversations.update(rows => rows.filter(row => row.id !== id));
  }

  load(more = false, background = false) {
    this.request?.unsubscribe();
    if (!background) {
      this.loading.set(true);
      this.error.set('');
    }
    if (!more) {
      if (!background) {
        this.conversations.set([]);
        this.total.set(0);
        this.nextPage = 0;
      }
      this.readIds.clear();
    }
    this.request = this.api.list(this.view(), more ? this.nextPage : 0).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: page => {
        this.error.set('');
        const incoming = page.items.map(row => this.readIds.has(row.id) ? {...row, unread: false} : row);
        const rows = this.conversations();
        const unique = new Map((more ? [...rows, ...incoming] : incoming).map(row => [row.id, row]));
        if (background && this.nextPage > 1 && page.total > page.size) {
          for (const row of rows) if (!unique.has(row.id)) unique.set(row.id, row);
        }
        this.conversations.set([...unique.values()]);
        this.total.set(page.total);
        if (!background || this.nextPage < 1 || page.total <= page.size) this.nextPage = page.page + 1;
        this.more.set(this.nextPage * page.size < page.total);
        this.loading.set(false);
      },
      error: e => {
        this.loading.set(false);
        if (e.status === 403 || e.status === 404) {
          this.active.set(null);
          this.conversations.set([]);
        }
        this.error.set(errorMessage(e));
      }
    });
  }

  markRead(id: string) {
    this.readIds.add(id);
    this.conversations.update(rows => rows.map(row => row.id === id ? {...row, unread: false} : row));
  }
}

