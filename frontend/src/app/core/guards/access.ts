import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { SessionService } from '../authentication/session.service';
import { allowed, landing } from '../permissions/navigation';

export const authenticated: CanActivateFn = (_, state) =>
  !!inject(SessionService).me() || inject(Router).createUrlTree(['/login'], {queryParams: {next: state.url}});

export const workspaceGuard: CanActivateFn = (_, state) => {
  const session = inject(SessionService), router = inject(Router);
  if (!session.me()) return router.createUrlTree(['/login'], {queryParams: {next: state.url}});
  if (!session.membership()) return router.createUrlTree(['/workspaces'], {queryParams: {next: state.url}});
  return true;
};

export const permissionGuard: CanActivateFn = route =>
  allowed(inject(SessionService).membership(), route.data['access']) || inject(Router).parseUrl('/denied');

export const homeGuard: CanActivateFn = () => {
  const session = inject(SessionService);
  return inject(Router).parseUrl(session.me() ? landing(session.membership()) : '/login');
};
export const guestGuard: CanActivateFn = () => !inject(SessionService).me() || inject(Router).parseUrl('/');
