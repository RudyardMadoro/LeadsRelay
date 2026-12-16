import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, debounceTime, EMPTY, startWith, Subject, switchMap } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { channel, channels, Lead, LeadServiceItem, LeadStage, stageTitle, terminal } from '../leads/lead.models';
import { destinations, TransitionComponent } from '../leads/transition.component';

@Component({
  selector: 'app-pipeline',
  imports: [DatePipe, RouterLink, ReactiveFormsModule, AvatarComponent, TransitionComponent],
  templateUrl: './pipeline.component.html',
  styleUrl: './pipeline.component.scss'
})
export class PipelineComponent {
  private readonly api = inject(LeadApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly retry = new Subject<void>();
  readonly form = inject(FormBuilder).nonNullable.group({search:'', serviceId:'', intakeSource:'', campaign:''});
  readonly stages = signal<LeadStage[] | null>(null);
  readonly services = signal<LeadServiceItem[]>([]);
  readonly serviceError = signal('');
  readonly error = signal('');
  readonly notice = signal('');
  readonly dragging = signal<Lead | null>(null);
  readonly editing = signal<{lead: Lead; target: string} | null>(null);
  readonly title = stageTitle;
  readonly channel = channel;
  readonly channels = channels;
  readonly terminal = terminal;

  constructor() {
    this.api.services().pipe(takeUntilDestroyed()).subscribe({
      next: items => this.services.set(items),
      error: err => this.serviceError.set(errorMessage(err))
    });
    this.form.valueChanges.pipe(debounceTime(300), takeUntilDestroyed()).subscribe(() => this.apply());
    this.route.queryParamMap.pipe(
      switchMap(params => {
        this.notice.set('');
        this.form.reset({
          search: params.get('search') ?? '', serviceId: params.get('serviceId') ?? '',
          campaign: params.get('campaign') ?? '', intakeSource: params.get('intakeSource') ?? ''
        }, {emitEvent:false});
        return this.retry.pipe(startWith(null));
      }),
      switchMap(() => {
        this.error.set('');
        this.stages.set(null);
        return this.api.pipeline(this.form.getRawValue()).pipe(catchError(err => {
          this.error.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(result => this.stages.set(result.stages));
  }

  apply() {
    const queryParams = Object.fromEntries(Object.entries(this.form.getRawValue()).filter(([, value]) => !!value));
    void this.router.navigate([], {relativeTo: this.route, queryParams, replaceUrl: true});
  }

  reset() {
    this.form.reset({}, {emitEvent: false});
    this.apply();
  }

  refresh(lead?: Lead) {
    this.editing.set(null);
    this.notice.set(lead ? lead.title + ' moved to ' + stageTitle(lead.status) + '.' : '');
    this.retry.next();
  }

  canDrop(stage: string) {
    const lead = this.dragging();
    return !!lead && destinations(lead.status).includes(stage);
  }

  drop(event: DragEvent, target: string) {
    event.preventDefault();
    const lead = this.dragging();
    if (lead && this.canDrop(target)) this.editing.set({lead, target});
    this.dragging.set(null);
  }
}
