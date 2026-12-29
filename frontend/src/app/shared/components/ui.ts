import { Component, computed, input, signal } from '@angular/core';

export function label(value: string | null | undefined): string {
  return (value ?? '').replaceAll('_', ' ').toLowerCase().replace(/\b\w/g, c => c.toUpperCase());
}

@Component({
  selector: 'app-avatar',
  template: `@if (src() && failed() !== src()) {
    <img class="avatar" alt="" [src]="src()" referrerpolicy="no-referrer" (error)="failed.set(src())">
  } @else { <span class="avatar" aria-hidden="true">{{ initials() }}</span> }`
})
export class AvatarComponent {
  readonly name = input<string | null>();
  readonly src = input<string | null>();
  readonly failed = signal<string | null | undefined>(null);
  readonly initials = computed(() => this.name()?.trim().split(/\s+/).slice(0, 2).map(part => part[0]).join('').toUpperCase() || '?');
}

@Component({
  selector: 'app-status-badge',
  template: '<span class="status-badge" [attr.data-tone]="tone()">{{ display() || label(status()) || "Unknown" }}</span>'
})
export class StatusBadgeComponent {
  readonly label = label;
  readonly display = input<string>();
  readonly status = input<string | null>();
  readonly tone = computed(() => {
    switch (this.status()?.toUpperCase()) {
      case 'WON': case 'ACTIVE': case 'COMPLETED': case 'VERIFIED': case 'CONNECTED': case 'DELIVERED': case 'READ': return 'success';
      case 'TOKEN_EXPIRED': case 'PERMISSION_REQUIRED': case 'ERROR': return 'danger';
      case 'PERMISSION_MISSING': case 'REAUTHORIZATION_REQUIRED': case 'CONFIGURATION_INCOMPLETE': return 'danger';
      case 'DEGRADED': case 'RETRY_SCHEDULED': return 'warning';
      case 'DISCONNECTED': return 'neutral';
      case 'LOST': case 'FAILED': case 'SUSPENDED': case 'OVERDUE': case 'URGENT': return 'danger';
      case 'PENDING': case 'HIGH': case 'UNASSIGNED': case 'PROPOSAL_SENT': case 'UNCERTAIN': return 'warning';
      case 'INACTIVE': case 'CANCELLED': case 'ARCHIVED': return 'neutral';
      default: return 'primary';
    }
  });
}

@Component({
  selector: 'app-brand',
  template: '<img src="mark.svg" alt="" width="32" height="32"><span>LeadsRelay</span>',
  styles: [':host {display:inline-flex;align-items:center;gap:.6rem;font-size:1.24rem;font-weight:700;letter-spacing:-.045em;color:var(--text)}']
})
export class BrandComponent {}
