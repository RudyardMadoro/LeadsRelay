import { DatePipe, TitleCasePipe } from '@angular/common';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { distinctUntilChanged, filter, map, Subscription } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { InboxApi } from './inbox-api.service';
import { ConversationSummary, InboxView } from './inbox.models';

@Component({
  selector: 'app-inbox',
  imports: [RouterLink, RouterOutlet, DatePipe, TitleCasePipe, AvatarComponent],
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
    return this.conversations().filter(item => (!this.channel() || item.channel === this.channel()) &&
      (!term || [item.customer, item.owner, item.leadTitle, item.receivingNumber]
        .some(field => field?.toLowerCase().includes(term))));
  });

  constructor() {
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

  load(more = false) {
    this.request?.unsubscribe();
    this.loading.set(true);
    this.error.set('');
    if (!more) {
      this.conversations.set([]);
      this.total.set(0);
      this.nextPage = 0;
      this.readIds.clear();
    }
    this.request = this.api.list(this.view(), this.nextPage).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: page => {
        const unique = new Map(this.conversations().map(row => [row.id, row]));
        for (const row of page.items) unique.set(row.id, this.readIds.has(row.id) ? {...row, unread: false} : row);
        this.conversations.set([...unique.values()]);
        this.total.set(page.total);
        this.nextPage = page.page + 1;
        this.more.set(this.nextPage * page.size < page.total);
        this.loading.set(false);
      },
      error: e => { this.loading.set(false); this.error.set(errorMessage(e)); }
    });
  }

  markRead(id: string) {
    this.readIds.add(id);
    this.conversations.update(rows => rows.map(row => row.id === id ? {...row, unread: false} : row));
  }
}

