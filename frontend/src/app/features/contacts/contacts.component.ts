import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, EMPTY, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { ConversationLauncherComponent } from '../inbox/conversation-launcher.component';
import { InstagramThreadsComponent } from '../inbox/instagram-threads.component';
import { LeadApi } from '../leads/lead-api.service';
import { LeadContact, RelatedLead } from '../leads/lead.models';
import { ContactSearchComponent } from './contact-search.component';

@Component({
  selector: 'app-contacts',
  imports: [WorkspaceDatePipe, RouterLink, AvatarComponent, ContactSearchComponent, ConversationLauncherComponent, InstagramThreadsComponent],
  templateUrl: './contacts.component.html'
})
export class ContactsComponent {
  private readonly api = inject(LeadApi);
  readonly workspaceId = inject(SessionService).workspaceId;
  readonly selection = new Subject<LeadContact>();
  readonly contact = signal<LeadContact | null>(null);
  readonly error = signal('');
  readonly related = signal<RelatedLead[] | null>(null);

  updatePhone(change: {contactId: string; phone: string}) {
    this.contact.update(person => person?.id === change.contactId ? {...person, phone: change.phone} : person);
  }

  constructor() {
    this.selection.pipe(
      switchMap(person => {
        this.contact.set(person);
        this.related.set(null);
        this.error.set('');
        return this.api.related(person.id).pipe(catchError(error => {
          this.error.set(errorMessage(error));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed()
    ).subscribe(leads => this.related.set(leads));
  }
}
