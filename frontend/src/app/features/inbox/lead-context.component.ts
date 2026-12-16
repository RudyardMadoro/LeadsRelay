import { Component, computed, inject, input } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, combineLatest, map, of, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { NotesComponent } from '../tasks/notes.component';
import { WorkApi } from '../tasks/work-api.service';
import { dueLabel } from '../tasks/work.models';
import { describeReferral, Thread } from './inbox.models';

@Component({
  selector: 'app-lead-context',
  imports: [NotesComponent, RouterLink, StatusBadgeComponent],
  templateUrl: './lead-context.component.html',
  styles: `
    section { padding: 1rem; border-bottom: 1px solid var(--border); }
    section:last-child { border-bottom: 0; }
    h2 { font-size: .95rem; margin-bottom: .6rem; }
    small { display: block; color: var(--muted); }
    p { white-space: pre-wrap; margin-bottom: .6rem; }
  `
})
export class LeadContextComponent {
  private readonly leads = inject(LeadApi);
  private readonly work = inject(WorkApi);
  readonly session = inject(SessionService);
  readonly thread = input.required<Thread>();
  readonly referral = describeReferral;
  readonly dueLabel = dueLabel;
  readonly retry = new Subject<void>();
  readonly context = toSignal(combineLatest([
    toObservable(computed(() => this.thread().leadId)),
    this.retry.pipe(startWith(null))
  ]).pipe(
    switchMap(([id]) => id ? this.leads.detail(id).pipe(
      switchMap(lead => this.work.tasks(id).pipe(
        map(tasks => ({lead, tasks: tasks.filter(task => task.status === 'OPEN'), error: ''})),
        catchError(e => of({lead, tasks: [], error: errorMessage(e)})),
        startWith({lead, tasks: null, error: ''})
      )),
      catchError(e => of({lead: null, tasks: [], error: errorMessage(e)})),
      startWith(null)
    ) : of(null))
  ));
}
