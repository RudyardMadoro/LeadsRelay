import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { AvatarComponent, label } from '../../shared/components/ui';

@Component({
  selector: 'app-profile',
  imports: [AvatarComponent, RouterLink],
  templateUrl: './profile.component.html'
})
export class ProfileComponent {
  readonly session = inject(SessionService);
  readonly label = label;
}
