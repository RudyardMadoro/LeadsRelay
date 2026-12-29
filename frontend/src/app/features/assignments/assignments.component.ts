import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, FormControl, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, combineLatest, debounceTime, EMPTY, map, Observable, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { channels, stageTitle, Lead, LeadPage, LeadServiceItem } from '../leads/lead.models';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { AssignmentApi, QueuePage, QueuedLead } from './assignment-api.service';

type Result = {queue: true; page: QueuePage} | {queue: false; page: LeadPage<Lead>};

@Component({
  selector: 'app-assignments',
  imports: [AvatarComponent, WorkspaceDatePipe, ReactiveFormsModule, RouterLink, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './assignments.component.html',
  styleUrl: './assignments.component.scss'
})
export class AssignmentsComponent {
  private readonly api = inject(AssignmentApi);
  private readonly leads = inject(LeadApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroy = inject(DestroyRef);
  private readonly session = inject(SessionService);
  readonly queue = this.route.snapshot.routeConfig?.path === 'unassigned';
  readonly manager = this.session.can('MANAGE_SALES');
  readonly canClaim = ['SALES_REPRESENTATIVE', 'SALES_MANAGER'].includes(this.session.membership()?.role ?? '');
  readonly search = new FormControl('', {nonNullable: true});
  readonly service = new FormControl('', {nonNullable: true});
  readonly queueFilters = inject(FormBuilder).nonNullable.group({teamId:'', channel:'', waitingMinutes:'', reason:''});
  readonly channels = channels.filter(c => c.id !== 'META');
  readonly title = stageTitle;
  readonly teams = signal<{id:string;name:string}[]>([]);
  readonly services = signal<LeadServiceItem[]>([]);
  readonly serviceError = signal('');
  readonly result = signal<Result | null>(null);
  readonly error = signal('');
  readonly claimError = signal('');
  readonly selected = signal<QueuedLead | null>(null);
  readonly saving = signal(false);
  readonly reload = new Subject<void>();

  constructor() {
    this.leads.services().pipe(takeUntilDestroyed()).subscribe({
      next: services => this.services.set(services),
      error: err => this.serviceError.set(errorMessage(err))
    });
    this.queueFilters.valueChanges.pipe(debounceTime(300),takeUntilDestroyed()).subscribe(() => this.filter());
    this.search.valueChanges.pipe(debounceTime(300), takeUntilDestroyed()).subscribe(() => this.filter());
    this.service.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.filter());
    combineLatest([this.route.queryParamMap, this.reload.pipe(startWith(null))]).pipe(
      switchMap(([params]) => {
        const search = params.get('search') ?? '';
        const serviceId = params.get('serviceId') ?? '';
        const page = Math.max(0, parseInt(params.get('page') || '0', 10) || 0);
        this.search.setValue(search, {emitEvent: false});
        this.service.setValue(serviceId, {emitEvent: false});
        this.queueFilters.reset({teamId:params.get('teamId') ?? '',channel:params.get('channel') ?? '',
          waitingMinutes:params.get('waitingMinutes') ?? '',reason:params.get('reason') ?? ''}, {emitEvent:false});
        this.result.set(null);
        this.error.set('');
        const request: Observable<Result> = this.queue
          ? this.api.queue(search, serviceId, page,this.queueFilters.getRawValue()).pipe(map(page => ({queue: true as const, page})))
          : this.leads.leads({search, serviceId, page, size: 20, assignedToMe: true})
            .pipe(map(page => ({queue: false as const, page})));
        return request.pipe(catchError(err => {
          this.error.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(result => {
      if (result.queue) this.teams.set(result.page.teams ?? []);
      this.result.set(result);
    });
  }

  waiting(since: string) {
    const minutes = Math.max(0, Math.floor((Date.now() - Date.parse(since)) / 60000));
    if (!Number.isFinite(minutes)) return '';
    if (minutes < 60) return minutes + ' min';
    return Math.floor(minutes / 60) + ' h ' + (minutes % 60) + ' min';
  }

  filter(page = 0) {
    const filters = this.queue ? Object.fromEntries(Object.entries(this.queueFilters.getRawValue()).filter(([,v]) => v)) : {};
    const queryParams = {...filters,search: this.search.value || null, serviceId: this.service.value || null, page: page || null};
    void this.router.navigate([], {relativeTo: this.route, queryParams, replaceUrl: true});
  }

  reset() {
    this.queueFilters.reset({}, {emitEvent:false});
    this.service.reset('', {emitEvent: false});
    this.search.reset('', {emitEvent: false});
    this.filter();
  }

  claim(lead: QueuedLead) {
    if (this.saving()) return;
    this.saving.set(true);
    this.api.claim(lead).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: updated => {
        this.saving.set(false);
        this.selected.set(null);
        void this.router.navigate(['/leads', updated.id]);
      },
      error: err => {
        this.saving.set(false);
        this.selected.set(null);
        this.claimError.set(errorMessage(err));
        this.reload.next();
      }
    });
  }
}
