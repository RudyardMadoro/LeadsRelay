import { Component, computed, inject, input, output, signal } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, combineLatest, map, of, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { OwnershipComponent } from '../assignments/ownership.component';
import { LeadApi } from '../leads/lead-api.service';
import { TransitionComponent } from '../leads/transition.component';
import { RemindersService } from '../reminders/reminders.service';
import { NotesComponent } from '../tasks/notes.component';
import { TaskEditorComponent } from '../tasks/task-editor.component';
import { WorkApi } from '../tasks/work-api.service';
import { dueLabel } from '../tasks/work.models';
import { describeReferral, Thread } from './inbox.models';
import { LinkConversationComponent } from './link-conversation.component';

@Component({
  selector: 'app-lead-context',
  imports: [NotesComponent, RouterLink, StatusBadgeComponent, LinkConversationComponent, OwnershipComponent, TaskEditorComponent, TransitionComponent],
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
  private readonly reminders = inject(RemindersService);
  readonly session = inject(SessionService);
  readonly thread = input.required<Thread>();
  readonly changed = output<void>();
  readonly editing = signal<'link' | 'task' | 'stage' | null>(null);
  readonly referral = describeReferral;
  readonly dueLabel = dueLabel;
  readonly retry = new Subject<void>();

  refresh() {
    this.editing.set(null);
    this.reminders.refresh();
    this.retry.next();
    this.changed.emit();
  }

  readonly context = toSignal(combineLatest([
    toObservable(computed(() => {
      const {leadId, channel, owner, stage} = this.thread();
      return channel === 'INSTAGRAM' ? {leadId, owner, stage} : {leadId};
    }, {equal: (a, b) => a.leadId === b.leadId && a.owner === b.owner && a.stage === b.stage})),
    this.retry.pipe(startWith(null))
  ]).pipe(
    switchMap(([{leadId: id}]) => id ? this.leads.detail(id).pipe(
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
