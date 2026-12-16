import { DatePipe } from '@angular/common';
import { afterNextRender, Component, computed, inject, Injector, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, EMPTY, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { displayValue } from '../facebook/facebook-api';
import { FacebookSourceComponent } from '../facebook/facebook-source.component';
import { LeadWorkComponent } from '../tasks/lead-work.component';
import { eventText } from './activity';
import { ConversationsComponent } from './conversations.component';
import { LeadApi } from './lead-api.service';
import { Lead, LeadEvent, LeadPage, channel, stageTitle, terminal } from './lead.models';
import { TransitionComponent } from './transition.component';

@Component({
  selector: 'app-lead-detail',
  imports: [DatePipe, RouterLink, AvatarComponent, StatusBadgeComponent, FacebookSourceComponent, LeadWorkComponent,
    ConversationsComponent, TransitionComponent],
  templateUrl: './lead-detail.component.html',
  styleUrl: './lead-detail.component.scss'
})
export class LeadDetailComponent {
  private readonly api = inject(LeadApi);
  private readonly route = inject(ActivatedRoute);
  private readonly injector = inject(Injector);
  private readonly page = new Subject<number>();
  private readonly retry = new Subject<void>();
  readonly workspaceId = inject(SessionService).workspaceId;
  readonly lead = signal<Lead | null>(null);
  readonly activity = signal<LeadPage<LeadEvent> | null>(null);
  readonly editing = signal(false);
  readonly loading = signal(true);
  readonly error = signal('');
  readonly activityError = signal('');
  readonly notice = signal(inject(Router).currentNavigation()?.extras.info === 'created' ? 'Lead created.' : '');
  readonly channel = channel;
  readonly terminal = terminal;
  readonly displayValue = displayValue;
  readonly eventText = eventText;
  readonly people = computed(() => {
    const lead = this.lead();
    return [...(lead?.collaborators ?? []), ...(lead?.primaryOwner ? [lead.primaryOwner] : [])];
  });

  constructor() {
    this.route.paramMap.pipe(
      switchMap(params => this.retry.pipe(startWith(null), switchMap(() => {
        this.loading.set(true);
        this.lead.set(null);
        this.activity.set(null);
        this.error.set('');
        this.editing.set(false);
        return this.api.detail(params.get('id')!).pipe(catchError(err => {
          this.error.set(errorMessage(err));
          this.loading.set(false);
          return EMPTY;
        }));
      }))),
      switchMap(lead => {
        this.lead.set(lead);
        this.loading.set(false);
        const fragment = this.route.snapshot.fragment;
        if (fragment) afterNextRender(() => this.focus(fragment), {injector: this.injector});
        return this.page.pipe(startWith(0), switchMap(page => {
          this.activityError.set('');
          this.activity.set(null);
          return this.api.activity(lead.id, page).pipe(catchError(err => {
            this.activityError.set(errorMessage(err));
            return EMPTY;
          }));
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(history => this.activity.set(history));
  }

  showPage(page = 0) { this.page.next(page); }

  reload() {
    this.notice.set('');
    this.retry.next();
  }

  update(result: Lead) {
    this.notice.set(this.editing() ? 'Lead moved to ' + stageTitle(result.status) + '.' : '');
    this.editing.set(false);
    this.lead.set(result);
    this.showPage();
  }

  focus(fragment: string) {
    if (!['ownership', 'tasks', 'notes', 'activity', 'conversations'].includes(fragment)) return;
    const section = document.getElementById(fragment);
    if (section) {
      section.tabIndex = -1;
      section.focus({preventScroll: true});
      section.scrollIntoView({block: 'start'});
    }
  }
}
