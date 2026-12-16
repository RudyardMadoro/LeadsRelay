import { Component, inject } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { label } from '../../shared/components/ui';

@Component({
  selector: 'app-auth',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './auth.component.html',
  styleUrl: './auth.component.scss'
})
export class AuthComponent {
  readonly session = inject(SessionService);
  private readonly route = inject(ActivatedRoute);
  private readonly fb = inject(FormBuilder).nonNullable;
  readonly mode = this.route.snapshot.routeConfig?.path;
  readonly label = label;
  readonly login = this.fb.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', Validators.required]
  });
  readonly invitation = this.fb.control('', Validators.required);
  readonly acceptance = this.fb.group({token: this.invitation});

  get target() {
    const url = this.route.snapshot.queryParamMap.get('next');
    return url && /^\/(?!\/)/.test(url) && !/^\/(workspaces|login)([?#]|$)/.test(url) ? url : '/';
  }

  submit() {
    this.login.markAllAsTouched();
    if (this.login.invalid) return;
    const {email, password} = this.login.getRawValue();
    void this.session.signIn(email, password, this.target);
    this.login.controls.password.reset();
  }

  accept() {
    const token = this.invitation.value.trim();
    if (!token) return;
    this.invitation.reset();
    void this.session.accept(token);
  }
}
