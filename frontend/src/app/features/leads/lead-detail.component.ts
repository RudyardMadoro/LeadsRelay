import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { afterNextRender, Component, computed, DestroyRef, inject, Injector, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, EMPTY, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, StatusBadgeComponent } from '../../shared/components/ui';
import { displayValue } from '../facebook/facebook-api';
import { FacebookSourceComponent } from '../facebook/facebook-source.component';
import { ConversationLauncherComponent } from '../inbox/conversation-launcher.component';
import { LeadWorkComponent } from '../tasks/lead-work.component';
import { eventText } from './activity';
import { ConversationsComponent } from './conversations.component';
import { FormsModule } from '@angular/forms';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { LeadSchema } from './lead-schema';
import { LeadFieldsComponent } from './lead-fields.component';
import { LeadApi } from './lead-api.service';
import { Lead, LeadEvent, LeadPage, channel, stageTitle, terminal } from './lead.models';
import { TransitionComponent } from './transition.component';

@Component({
  selector: 'app-lead-detail',
  imports: [WorkspaceDatePipe, RouterLink, AvatarComponent, StatusBadgeComponent, FacebookSourceComponent, LeadWorkComponent,
    ConversationsComponent, TransitionComponent, ConversationLauncherComponent, FormsModule, LeadFieldsComponent, WorkDialogComponent],
  templateUrl: './lead-detail.component.html',
  styleUrl: './lead-detail.component.scss'
})
export class LeadDetailComponent {
  private readonly api = inject(LeadApi);
  private readonly route = inject(ActivatedRoute);
  private readonly injector = inject(Injector);
  private readonly page = new Subject<number>();
  private readonly retry = new Subject<void>();
  private readonly launcher = viewChild.required(ConversationLauncherComponent);
  private readonly conversations = viewChild(ConversationsComponent);
  private readonly origin = inject(Router).currentNavigation()?.extras.info;
  private readonly destroy = inject(DestroyRef);
  readonly session = inject(SessionService);
  readonly schema = signal<LeadSchema | null>(null);
  readonly schemaError = signal('');
  readonly dialog = signal<'fields' | 'reroute' | null>(null);
  readonly saving = signal(false);
  readonly saveError = signal('');
  reason = '';
  confirmed = false;
  readonly pipeline = computed(() => this.schema()?.pipelines.find(p => p.id === this.lead()?.pipelineId));
  readonly workspaceId = inject(SessionService).workspaceId;
  readonly lead = signal<Lead | null>(null);
  readonly activity = signal<LeadPage<LeadEvent> | null>(null);
  readonly editing = signal(false);
  readonly loading = signal(true);
  readonly error = signal('');
  readonly activityError = signal('');
  readonly notice = signal(this.origin === 'created' || this.origin === 'createdAndStart' ? 'Lead created.' : '');
  readonly channel = channel;
  readonly terminal = terminal;
  readonly displayValue = displayValue;
  readonly eventText = eventText;
  readonly people = computed(() => {
    const lead = this.lead();
    return [...(lead?.collaborators ?? []), ...(lead?.primaryOwner ? [lead.primaryOwner] : [])];
  });

  constructor() {
    this.api.schema().pipe(takeUntilDestroyed()).subscribe({
      next: schema => this.schema.set(schema),
      error: err => this.schemaError.set(errorMessage(err))
    });
    // Only the navigation following a successful save carries this transient instruction.
    let startAfterSave = this.origin === 'createdAndStart';
    this.route.paramMap.pipe(
      switchMap(params => this.retry.pipe(startWith(null), switchMap(() => {
        this.loading.set(true);
        this.lead.set(null);
        this.activity.set(null);
        this.error.set('');
        this.editing.set(false);
        this.dialog.set(null);
        return this.api.detail(params.get('id')!).pipe(catchError(err => {
          this.error.set(errorMessage(err));
          this.loading.set(false);
          return EMPTY;
        }));
      }))),
      switchMap(lead => {
        this.lead.set(lead);
        this.loading.set(false);
        if (startAfterSave) {
          startAfterSave = false;
          afterNextRender(() => {
            if (this.lead()?.id === lead.id) this.startConversation(lead);
          }, {injector: this.injector});
        }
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

  open(kind: 'fields'|'reroute') {
    this.reason = '';
    this.confirmed = false;
    this.saveError.set('');
    this.dialog.set(kind);
  }

  saveFields(editor: LeadFieldsComponent) {
    const values = editor.read();
    if (!values || this.saving()) return;
    this.saving.set(true);
    this.api.saveFields(this.lead()!,values).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: lead => {
        this.saving.set(false);
        this.dialog.set(null);
        this.update(lead);
        this.notice.set('Lead fields saved.');
      },
      error: e => { this.saveError.set(errorMessage(e)); this.saving.set(false); }
    });
  }

  reroute() {
    if (this.saving() || !this.reason.trim() || !this.confirmed) return;
    this.saving.set(true);
    this.api.reroute(this.lead()!,this.reason.trim()).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => {
        this.saving.set(false);
        this.dialog.set(null);
        this.reload();
        this.notice.set(result.explanation);
      },
      error: e => { this.saveError.set(errorMessage(e)); this.saving.set(false); }
    });
  }

  showPage(page = 0) { this.page.next(page); }

  startConversation(lead: Lead) {
    this.launcher().start({leadId: lead.id, contactId: lead.contact.id});
  }

  refreshConversations() {
    this.showPage();
    this.conversations()?.revision.update(value => value + 1);
  }

  updatePhone(change: {contactId: string; phone: string}) {
    this.lead.update(lead => lead?.contact.id === change.contactId
      ? {...lead, contact: {...lead.contact, phone: change.phone}} : lead);
  }

  reload() {
    this.notice.set('');
    this.retry.next();
  }

  update(result: Lead) {
    this.notice.set(this.editing() ? 'Lead moved to ' + (result.stageName || stageTitle(result.status)) + '.' : '');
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
