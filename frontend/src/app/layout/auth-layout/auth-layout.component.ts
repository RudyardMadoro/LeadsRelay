import { Component, inject } from '@angular/core';
import { RouterLink, RouterOutlet } from '@angular/router';
import { DisplayService } from '../../core/services/display.service';
import { SessionService } from '../../core/authentication/session.service';
import { BrandComponent } from '../../shared/components/ui';

@Component({
  selector:'app-auth-layout',
  imports: [RouterLink, RouterOutlet, BrandComponent],
  templateUrl: './auth-layout.component.html',
  styleUrl: './auth-layout.component.scss'
})
export class AuthLayoutComponent {
  readonly display = inject(DisplayService);
  readonly session = inject(SessionService);
}
