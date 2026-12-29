import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { label } from '../../shared/components/ui';
import { AdminApi } from './admin-api.service';

@Component({
  selector:'app-audit',
  imports:[WorkspaceDatePipe],
  templateUrl:'./audit.component.html'
})
export class AuditComponent {
  private readonly api = inject(AdminApi);
  private readonly session = inject(SessionService);
  readonly label = label;
  readonly message = errorMessage;
  readonly page = signal(0);
  readonly entries = rxResource({params: () => this.page(), stream: ({params}) => this.api.audit(params * 50)});
  readonly actors = rxResource({
    params: () => this.session.can('MANAGE_USERS') ? true : undefined,
    stream: () => this.api.members().pipe(map(members => new Map(members.map(m => [m.userId, m.displayName]))))
  });

  actor(id: string | null) {
    if (!id) return 'System';
    if (id === this.session.me()?.user.id) return this.session.me()?.user.displayName;
    return (this.actors.hasValue() && this.actors.value().get(id)) || 'Workspace user';
  }
}
