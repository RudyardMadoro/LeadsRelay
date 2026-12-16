import { Component, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { LeadApi } from '../leads/lead-api.service';
import { LeadServiceItem } from '../leads/lead.models';
import { AdminApi } from './admin-api.service';
import { adminAction } from './admin-action';

@Component({
  selector: 'app-services',
  imports: [StatusBadgeComponent, ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './services.component.html'
})
export class ServicesComponent {
  private readonly api = inject(AdminApi);
  private readonly leads = inject(LeadApi);
  private readonly session = inject(SessionService);
  readonly manager = this.session.can('MANAGE_SALES');
  readonly canList = this.session.can('VIEW_SALES_DATA');
  readonly message = errorMessage;
  readonly action = adminAction();
  readonly name = new FormControl('', {nonNullable:true});
  readonly form = new FormGroup({name: this.name});
  readonly items = rxResource({
    params: () => this.canList ? true : undefined,
    stream: () => this.leads.services()
  });
  readonly selected = signal<LeadServiceItem | null>(null);

  add() {
    const name = this.name.value.trim();
    if (!name || this.name.invalid) return;
    this.action.run(this.api.addService(name), 'Service added.', () => {
      this.name.reset();
      if (this.canList) this.items.reload();
    });
  }

  deactivate(service: LeadServiceItem) {
    this.action.run(this.api.deactivateService(service.id), 'Service deactivated.', () => {
      this.selected.set(null);
      this.items.reload();
    });
  }
}
