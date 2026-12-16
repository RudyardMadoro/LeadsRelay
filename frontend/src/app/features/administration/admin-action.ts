import { DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { finalize, Observable } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';

// Local to each page, including its confirmation dialog.
export function adminAction() {
  const destroy = inject(DestroyRef);
  const error = signal('');
  const success = signal('');
  const saving = signal(false);
  const clear = () => { error.set(''); success.set(''); };

  function run<T>(operation: Observable<T>, message: string, accept: (result: T) => void) {
    if (saving()) return;
    clear();
    saving.set(true);
    operation.pipe(takeUntilDestroyed(destroy), finalize(() => saving.set(false))).subscribe({
      next: result => { success.set(message); accept(result); },
      error: err => error.set(errorMessage(err))
    });
  }
  return {saving, success, error, clear, run};
}
