import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AdminApi, Grants, Invitation } from './admin-api.service';
import { adminAction } from './admin-action';
import { GrantsComponent } from './grants.component';

@Component({
  selector:'app-invitations',
  imports:[GrantsComponent, ReactiveFormsModule, WorkspaceDatePipe],
  templateUrl:'./invitations.component.html'
})
export class InvitationsComponent {
  private readonly api = inject(AdminApi);
  private readonly session = inject(SessionService);
  readonly action = adminAction();
  readonly message = errorMessage;
  readonly email = new FormControl('', {nonNullable:true, validators:[Validators.required, Validators.email]});
  readonly teamIds = new FormControl<string[]>([], {nonNullable:true});
  readonly form = new FormGroup({email: this.email, teamIds: this.teamIds});
  readonly teams = rxResource({params: () => this.session.can('MANAGE_TEAMS') ? true : undefined, stream: () => this.api.teams()});
  readonly issued = signal<Invitation | null>(null);
  readonly recipient = signal('');
  readonly show = signal(false);

  invite(grants: Grants) {
    if (this.email.invalid || this.issued()) return;
    const email = this.email.value.trim();
    this.action.run(this.api.invite(email, grants, this.teamIds.value), 'Invitation issued.', invite => {
      this.show.set(false);
      this.recipient.set(email);
      this.issued.set(invite);
      this.email.reset();
      this.teamIds.reset();
    });
  }

  resend(invite: Invitation) {
    if (!confirm('Issue a replacement and invalidate the previous invitation?')) return;
    this.action.run(this.api.resend(invite), 'Replacement issued.', result => {
      this.issued.set(result);
      this.show.set(false);
    });
  }

  revoke(invite: Invitation) {
    if (!confirm('Revoke the invitation for ' + this.recipient() + '?')) return;
    this.action.run(this.api.revoke(invite), 'Invitation revoked.', () => this.issued.set(null));
  }
}
