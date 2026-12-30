import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { DecimalPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Observable, Subject, catchError, map, of, startWith, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { WorkspaceApi, errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { LeadPage, stageTitle, terminal } from '../leads/lead.models';
import { WorkApi } from '../tasks/work-api.service';
import { dueLabel, isFollowUp } from '../tasks/work.models';
import { acquisition, dateRange, ownerTotals } from './acquisition';

interface ConversationPreview {
  id: string;
  customer: string;
  channel: string;
  avatarUrl?: string;
  receivingNumber: string;
  latestCustomerAt: string | null;
  unread: boolean;
}

function widget<T>(request: () => Observable<T>) {
  const retry = new Subject<void>();
  const data = signal<T | null>(null);
  const error = signal('');
  retry.pipe(startWith(undefined), switchMap(() => {
    data.set(null);
    error.set('');
    return request().pipe(catchError(e => {
      error.set(errorMessage(e));
      return of(null);
    }));
  }), takeUntilDestroyed()).subscribe(value => data.set(value));
  return {data, error, refresh: () => retry.next()};
}

@Component({
  selector: 'app-dashboard',
  imports: [WorkspaceDatePipe, DecimalPipe, RouterLink, FormsModule, AvatarComponent, StatusBadgeComponent],
  templateUrl: './dashboard.component.html',
  styleUrl: './dashboard.component.scss'
})
export class DashboardComponent {
  private readonly api = inject(WorkspaceApi);
  private readonly leads = inject(LeadApi);
  private readonly work = inject(WorkApi);
  readonly pipeline = widget(() => this.leads.pipeline());
  readonly queue = widget(() => this.api.get<{total: number}>('queues/unassigned?size=1'));
  readonly conversations = widget(() => this.api.get<LeadPage<ConversationPreview>>('inbox?size=4'));
  readonly tasks = widget(() => this.work.mine().pipe(map(items => {
    const open = items.filter(task => task.status === 'OPEN');
    return [
      {label: 'Overdue tasks', late: true, items: open.filter(t => t.overdue)},
      {label: 'Upcoming follow-ups', late: false, items: open.filter(t => !t.overdue && isFollowUp(t))}
    ];
  })));
  readonly onboardingMember = inject(SessionService).membership?.();
  readonly timeZone = inject(SessionService).membership?.()?.timezone || Intl.DateTimeFormat().resolvedOptions().timeZone;
  readonly dueLabel = dueLabel;
  readonly period = signal('30');
  readonly range = signal(dateRange(this.period(), new Date()));
  readonly stages = computed(() => this.pipeline.data()?.stages ?? []);
  // /pipeline is an unpaginated, access-scoped projection. The queue has separate visibility rules.
  readonly all = computed(() => this.stages().flatMap(stage => stage.items));
  readonly recent = computed(() => [...this.all()].sort((a,b) => Date.parse(b.createdAt)-Date.parse(a.createdAt)).slice(0,5));
  readonly owners = computed(() => ownerTotals(this.all()));
  readonly trend = computed(() => acquisition(this.all(), this.range().start, this.range().end, this.timeZone));
  readonly metrics = computed(() => {
    const leads = this.pipeline.data();
    const count = (stage: string) => leads ? this.stages().filter(s => s.id === stage).reduce((n,s) => n + s.count,0) : null;
    return [
      {label: 'Total leads', amount: leads ? this.all().length : null, icon: 'users', path: '/leads', status: '', color: 'primary'},
      {label: 'New leads', amount: count('NEW'), icon: 'user-plus', path: '/leads', status: 'NEW', color: 'teal'},
      {label: 'Unassigned leads', amount: this.queue.data()?.total, icon: 'user-exclamation', path: '/unassigned', status: '', color: 'warning'},
      {label: 'Converted leads', amount: count('WON'), icon: 'trophy', path: '/leads', status: 'WON', color: 'success'}
    ];
  });
  readonly distribution = computed(() => this.stages().map(stage => ({
    id: stage.id, stageId:stage.stageId, pipelineId:stage.pipelineId, label: stage.name || stageTitle(stage.id), count: stage.count,
    pct: 100 * stage.count / (this.all().length || 1), terminal: terminal(stage.id)
  })));

  setPeriod(value: string) {
    this.period.set(value);
    if (value !== 'custom') this.range.set(dateRange(value, new Date()));
  }

  setBoundary(name: 'start' | 'end', value: string) {
    this.range.update(range => ({...range, [name]: value}));
  }
}
