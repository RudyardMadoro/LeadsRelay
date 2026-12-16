import { DatePipe } from '@angular/common';
import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormsModule, ReactiveFormsModule, Validators } from '@angular/forms';
import { catchError, EMPTY, Observable, startWith, Subject, switchMap } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { WorkApi } from './work-api.service';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { InternalNote } from './work.models';

function noteControl() {
  return new FormControl('', {
    nonNullable: true, validators: [Validators.required, Validators.pattern(/\S/), Validators.maxLength(10000)]
  });
}

@Component({
  selector: 'app-notes',
  imports: [AvatarComponent, DatePipe, FormsModule, ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './notes.component.html',
  styleUrl: './notes.component.scss'
})
export class NotesComponent implements OnInit {
  private readonly api = inject(WorkApi);
  private readonly destroy = inject(DestroyRef);
  private readonly manager = inject(SessionService).can('MANAGE_SALES');
  private readonly own = new Set<string>();
  readonly leadId = input.required<string>();
  readonly changed = output<void>();
  readonly reload = new Subject<void>();
  readonly items = signal<InternalNote[] | null>(null);
  readonly draft = noteControl();
  readonly editedBody = noteControl();
  readonly editing = signal<InternalNote | null>(null);
  readonly redacting = signal<InternalNote | null>(null);
  readonly error = signal('');
  readonly saving = signal(false);

  ngOnInit() {
    this.reload.pipe(
      startWith(null),
      switchMap(() => {
        this.error.set('');
        this.items.set(null);
        return this.api.notes(this.leadId()).pipe(catchError(err => {
          this.error.set(errorMessage(err));
          return EMPTY;
        }));
      }),
      takeUntilDestroyed(this.destroy)
    ).subscribe(notes => this.items.set(notes));
  }

  canChange(note: InternalNote) {
    // GET /notes only returns the author's display label. Never infer ownership from a name.
    return !note.redactedAt && (this.manager || this.own.has(note.id));
  }

  edit(note: InternalNote) {
    this.editedBody.setValue(note.body);
    this.editing.set(note);
  }

  post() {
    if (this.draft.invalid) return;
    this.save(this.api.saveNote(this.leadId(), this.draft.value.trim()), true);
  }

  update(note: InternalNote) {
    if (!this.canChange(note) || this.editedBody.invalid) return;
    this.save(this.api.saveNote(this.leadId(), this.editedBody.value.trim(), note));
  }

  redact(note: InternalNote) {
    if (this.canChange(note)) this.save(this.api.redact(this.leadId(), note));
  }

  private save(request: Observable<InternalNote>, creating = false) {
    if (this.saving()) return;
    this.saving.set(true);
    this.error.set('');
    request.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: note => {
        if (creating) {
          this.own.add(note.id);
          this.draft.reset();
        }
        this.items.update(notes => creating ? [note, ...(notes ?? [])] :
          (notes ?? []).map(item => item.id === note.id ? note : item));
        this.saving.set(false);
        this.editing.set(null);
        this.redacting.set(null);
        this.editedBody.reset();
        this.changed.emit();
      },
      error: err => {
        this.saving.set(false);
        this.editing.set(null);
        this.redacting.set(null);
        this.error.set(errorMessage(err));
      }
    });
  }
}
