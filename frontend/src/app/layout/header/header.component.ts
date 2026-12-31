import { Component, computed, inject, output } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { billingAllows, navigation } from '../../core/permissions/navigation';
import { DisplayService } from '../../core/services/display.service';
import { RemindersService } from '../../features/reminders/reminders.service';
import { AvatarComponent, label } from '../../shared/components/ui';

@Component({
  selector: 'app-header',
  imports: [AvatarComponent, RouterLink],
  templateUrl: './header.component.html',
  styleUrl: './header.component.scss'
})
export class HeaderComponent {
  readonly menuToggle = output<void>();
  readonly session = inject(SessionService);
  readonly display = inject(DisplayService);
  readonly reminders = inject(RemindersService);
  readonly label = label;
  readonly sales = computed(() => this.session.can('VIEW_SALES_DATA') && billingAllows(this.session.membership()));
  readonly feature = (key: string) => billingAllows(this.session.membership(), key);
  readonly integrations = computed(() => navigation(this.session.membership()).find(group => group.name === 'Integrations'));
  private readonly router = inject(Router);

  search(query: string) {
    void this.router.navigate(['/leads'], {queryParams: {search: query.trim() || null}});
  }

  switchWorkspace(select: HTMLSelectElement) {
    const id = select.value;
    select.value = this.session.workspaceId();
    if (id !== select.value) void this.session.choose(id);
  }
}

