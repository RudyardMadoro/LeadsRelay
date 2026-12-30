import { Component, computed, inject, input, linkedSignal } from '@angular/core';
import { SessionService } from '../../core/authentication/session.service';
import { label } from '../../shared/components/ui';
import { builtIn, Grants } from './admin-api.service';

@Component({
  selector: 'app-grants',
  templateUrl: './grants.component.html'
})
export class GrantsComponent {
  private readonly session = inject(SessionService);
  readonly initial = input<Grants>();
  readonly label = label;
  readonly role = linkedSignal(() => this.initial()?.role ?? 'SALES_REPRESENTATIVE');
  readonly roles = Object.keys(builtIn).filter(role => role !== 'WORKSPACE_ADMIN' || this.session.admin());
  readonly inherited = computed(() => builtIn[this.role()]);
  readonly options = [...new Set([...Object.values(builtIn).flat(), 'EXPORT_DATA', 'COMMISSION_TEAM'])]
    .filter(permission => this.session.admin() || this.session.can(permission));

  // /members returns the union of role defaults and explicit grants.
  readonly selected = linkedSignal(() => {
    const current = this.initial();
    return current ? current.permissions.filter(p => !builtIn[current.role].includes(p)) : [];
  });

  toggle(permission: string) {
    this.selected.update(items => items.includes(permission) ? items.filter(p => p !== permission) : [...items, permission]);
  }

  value(): Grants {
    return {role:this.role(), permissions:this.selected().filter(p => !this.inherited().includes(p))};
  }
}
