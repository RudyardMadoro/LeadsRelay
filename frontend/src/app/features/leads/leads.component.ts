import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { DecimalPipe } from '@angular/common';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { EMPTY, Subject, catchError, debounceTime, map, of, startWith, switchMap, tap } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { FacebookFilters } from '../facebook/facebook-api';
import { ConversationLauncherComponent } from '../inbox/conversation-launcher.component';
import { SessionService } from '../../core/authentication/session.service';
import { LeadSchema } from './lead-schema';
import { TransitionComponent } from './transition.component';
import { LeadApi } from './lead-api.service';
import { Lead, LeadPage, LeadServiceItem, channel, channels, stageIds, stageTitle } from './lead.models';
import { blankFilters, fullProjection, needsLocalProjection, pageSize, project, requestFilters } from './lead-list-query';

@Component({
  selector: 'app-leads',
  imports: [RouterLink, WorkspaceDatePipe, DecimalPipe, ReactiveFormsModule, AvatarComponent, StatusBadgeComponent, ConversationLauncherComponent, TransitionComponent],
  templateUrl: './leads.component.html',
  styleUrl: './leads.component.scss'
})
export class LeadsComponent {
  private readonly destroy = inject(DestroyRef);
  private readonly api = inject(LeadApi);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly retry$ = new Subject<void>();
  private cached?: {key: string; data: Lead[]};
  readonly timezone = inject(SessionService).membership()?.timezone;
  readonly editing = signal<Lead | null>(null);
  readonly notice = signal(this.router.currentNavigation()?.extras.info === 'routed' ? 'Lead saved and routed outside your current assignment scope.' : '');
  readonly schema = signal<LeadSchema | null>(null);
  readonly criteria = inject(FormBuilder).nonNullable.group(blankFilters);
  readonly result = signal<LeadPage<Lead> | null>(null);
  readonly error = signal('');
  readonly filterError = signal('');
  readonly services = signal<LeadServiceItem[]>([]);
  readonly facebook = signal<FacebookFilters | null>(null);
  readonly stages = stageIds;
  readonly title = stageTitle;
  readonly channels = channels;
  readonly channel = channel;
  readonly advanced = signal(false);
  readonly pageSize = pageSize;

  constructor() {
    this.api.schema().pipe(takeUntilDestroyed()).subscribe({
      next: data => { this.services.set(data.services); this.schema.set(data); },
      error: e => this.filterError.set(errorMessage(e))
    });
    const controls = this.criteria.controls;
    controls.pipelineId.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.criteria.patchValue({stageId:'',status:''}, {emitEvent:false}));
    controls.customFieldId.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => controls.customValue.setValue('', {emitEvent:false}));
    controls.intakeSource.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => {
      this.criteria.patchValue({pageId:'', formId:'', submittedFrom:'', submittedTo:''}, {emitEvent:false});
    });
    controls.pageId.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => controls.formId.setValue('', {emitEvent:false}));
    this.criteria.valueChanges.pipe(debounceTime(300), takeUntilDestroyed()).subscribe(() => this.apply());
    this.retry$.pipe(
      startWith(undefined),
      switchMap(() => this.route.queryParamMap),
      switchMap(params => {
        const f = {...blankFilters};
        for (const key of Object.keys(f) as (keyof typeof f)[]) f[key] = params.get(key) ?? '';
        this.criteria.reset(f, {emitEvent:false});
        if (f.customFieldId || f.representative || f.createdFrom || f.createdTo || f.campaign || f.assignedToMe) this.advanced.set(true);
        if (f.intakeSource === 'FACEBOOK_LEAD_ADS' && !this.facebook()) this.loadFacebook();
        const page = Math.max(0, Math.floor(Number(params.get('page')) || 0));
        this.result.set(null);
        this.error.set('');
        if ((f.submittedTo && f.submittedFrom > f.submittedTo) || (f.createdTo && f.createdFrom > f.createdTo)) {
          this.error.set('Set the end date on or after the start date.');
          return EMPTY;
        }
        const key = JSON.stringify(requestFilters(f));
        if (this.cached?.key !== key || !needsLocalProjection(f)) this.cached = undefined;
        const request = !needsLocalProjection(f)
          ? this.api.leads({...requestFilters(f), page, size:pageSize})
          : (this.cached ? of(this.cached.data) : fullProjection(this.api, f).pipe(tap(data => this.cached = {key,data})))
            .pipe(map(data => project(data, f, page, this.timezone)));
        return request.pipe(catchError(e => {
          this.error.set(errorMessage(e));
          return EMPTY;
        }));
      }), takeUntilDestroyed()
    ).subscribe(result => this.result.set(result));
  }

  private loadFacebook() {
    this.facebook.set({pages: [], forms: []});
    this.api.facebookFilters().pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: data => this.facebook.set(data),
      error: e => {
        this.facebook.set(null);
        this.filterError.set(errorMessage(e));
      }
    });
  }

  apply(page = 0) {
    const values = Object.entries(this.criteria.getRawValue()).filter(([,value]) => value !== '');
    const queryParams = {...Object.fromEntries(values), page: page || null};
    void this.router.navigate([], {relativeTo: this.route, queryParams, replaceUrl: true});
  }

  clear() {
    this.criteria.reset(blankFilters, {emitEvent: false});
    this.apply();
  }

  pipeline(id?: string) {
    return this.schema()?.pipelines.find(p => p.id === id);
  }

  refresh(lead?: Lead) {
    this.editing.set(null);
    this.notice.set(lead ? lead.title + ' moved to ' + (lead.stageName || stageTitle(lead.status)) + '.' : '');
    this.retry();
  }

  retry() {
    this.cached = undefined;
    this.retry$.next();
  }
}
