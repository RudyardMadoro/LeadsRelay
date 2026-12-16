import { Component, computed, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, label, StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { AdminApi, Grants, Member } from './admin-api.service';
import { adminAction } from './admin-action';
import { GrantsComponent } from './grants.component';

@Component({
  selector: 'app-users',
  templateUrl: './users.component.html',
  styleUrl: './users.component.scss',
  imports: [RouterLink, AvatarComponent, StatusBadgeComponent, WorkDialogComponent, GrantsComponent]
})
export class UsersComponent {
  readonly session = inject(SessionService);
  private readonly router = inject(Router);
  private readonly api = inject(AdminApi);
  readonly action = adminAction();
  readonly label = label;
  readonly message = errorMessage;
  readonly users = rxResource({stream: () => this.api.members()});
  readonly search = signal('');
  readonly filtered = computed(() => (this.users.value() ?? []).filter(member =>
    [member.displayName, member.email, label(member.role)].join(' ').toLowerCase().includes(this.search())));
  readonly edit = signal<{person: Member; role: boolean} | null>(null);

  open(person: Member, role: boolean) {
    this.action.clear();
    this.edit.set({person, role});
  }

  save(person: Member, reason: string, grants?: Grants) {
    const request = grants ? this.api.changeRole(person, grants, reason) : this.api.status(person, reason);
    this.action.run(request, 'Membership updated.', async () => {
      this.edit.set(null);
      if (person.userId === this.session.me()?.user.id) {
        await this.router.navigateByUrl('/workspaces');
        await this.session.restore();
        if (!this.session.me()) await this.router.navigateByUrl('/login');
      } else this.users.reload();
    });
  }
}
