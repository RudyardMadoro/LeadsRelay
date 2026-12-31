import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, takeUntil, throwError } from 'rxjs';
import { SessionService } from '../authentication/session.service';

export const sessionInterceptor: HttpInterceptorFn = (request, next) => {
  if (!request.url.startsWith('/api/')) return next(request);
  const response = next(request.clone({withCredentials: true}));
  if (!request.url.startsWith('/api/workspaces/')) return response;

  const session = inject(SessionService);
  if (!session.workspaceId() || !request.url.startsWith('/api/workspaces/' + encodeURIComponent(session.workspaceId()) + '/')) {
    return throwError(() => new Error('Workspace changed.'));
  }
  return response.pipe(
    takeUntil(session.invalidate),
    catchError(error => {
      if (error instanceof HttpErrorResponse && error.status === 401) session.expire();
      if (error instanceof HttpErrorResponse && error.status===402) {
        const problem=error.error?.error;
        if(problem?.feature||problem?.metric)session.billingRestriction.set({key:problem.feature||problem.metric,message:problem.message});
      }
      if (error instanceof HttpErrorResponse && error.status === 423) void session.unavailable();
      return throwError(() => error);
    })
  );
};
