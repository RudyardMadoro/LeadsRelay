import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { afterNextRender, Component, computed, DestroyRef, ElementRef, inject, Injector, input, OnInit, output, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule, ReactiveFormsModule } from '@angular/forms';
import { catchError, EMPTY, Observable, startWith, Subject, switchMap } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { noteControl, NoteDraft, NoteDrafts, noteLimit } from './note-drafts.service';
import { NotePreviewComponent } from './note-preview.component';
import { WorkApi } from './work-api.service';
import { InternalNote } from './work.models';

@Component({
  selector: 'app-notes',
  imports: [AvatarComponent, WorkspaceDatePipe, FormsModule, ReactiveFormsModule, WorkDialogComponent, NotePreviewComponent],
  templateUrl: './notes.component.html',
  styleUrl: './notes.component.scss'
})
export class NotesComponent implements OnInit {
  private readonly api = inject(WorkApi);
  private readonly destroy = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly drafts = inject(NoteDrafts);
  private readonly editor = viewChild<ElementRef<HTMLTextAreaElement>>('editor');
  private readonly addButton = viewChild<ElementRef<HTMLButtonElement>>('addButton');
  readonly leadId = input.required<string>();
  readonly conversationId = input<string>();
  readonly changed = output<void>();
  readonly reload = new Subject<void>();
  readonly items = signal<InternalNote[] | null>(null);
  readonly canWrite = this.drafts.canWrite;
  readonly limit = noteLimit;
  readonly composing = signal(false);
  readonly notice = signal('');
  readonly recent = 3;
  readonly pageSize = 10;
  readonly visibleCount = signal(this.recent);
  readonly visible = computed(() => this.conversationId() ? this.items()?.slice(0, this.visibleCount()) : this.items());
  draft!: NoteDraft;
  readonly editedBody = noteControl();
  readonly editing = signal<InternalNote | null>(null);
  readonly redacting = signal<InternalNote | null>(null);
  readonly error = signal('');
  private readonly changing = signal(false);
  readonly saving = computed(() => this.changing() || this.draft.saving());

  ngOnInit() {
    this.draft = this.drafts.open(this.leadId(), this.conversationId());
    this.composing.set(!!this.draft.body.value);
    this.draft.created.pipe(takeUntilDestroyed(this.destroy)).subscribe(note => {
      // A return to this thread may have started a GET before the POST committed.
      if (!this.items()) this.reload.next();
      this.items.update(notes => [note, ...(notes ?? []).filter(item => item.id !== note.id)]);
      this.closeEditor();
      this.notice.set('Internal note saved.');
      this.changed.emit();
    });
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
    return this.canWrite() && !note.redactedAt && note.canChange;
  }

  add() {
    this.notice.set('');
    this.composing.set(true);
    afterNextRender(() => {
      const editor = this.editor()?.nativeElement;
      editor?.focus();
      editor?.form?.scrollIntoView({block: 'nearest'});
    }, {injector: this.injector});
  }

  cancel() {
    if (this.draft.saving()) return;
    this.draft.body.reset();
    this.closeEditor();
  }

  private closeEditor() {
    const form = this.editor()?.nativeElement.form;
    this.composing.set(false);
    if (form?.contains(form.ownerDocument.activeElement)) {
      afterNextRender(() => this.addButton()?.nativeElement.focus({preventScroll: true}), {injector: this.injector});
    }
  }

  shortcut(event: KeyboardEvent) {
    if (event.key !== 'Enter') return;
    event.stopPropagation();
    if (!event.isComposing && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      this.post();
    }
  }

  edit(note: InternalNote) {
    this.editedBody.setValue(note.body);
    this.editing.set(note);
  }

  post() {
    if (this.saving() || !this.items() || this.draft.body.invalid) return;
    this.notice.set('');
    this.drafts.post(this.draft);
  }

  update(note: InternalNote) {
    if (!this.canChange(note) || this.editedBody.invalid) return;
    this.save(this.api.saveNote(this.leadId(), this.editedBody.value.trim(), {existing: note}));
  }

  redact(note: InternalNote) {
    if (this.canChange(note)) this.save(this.api.redact(this.leadId(), note));
  }

  private save(request: Observable<InternalNote>) {
    if (this.saving()) return;
    this.changing.set(true);
    this.error.set('');
    this.notice.set('');
    request.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: note => {
        this.items.update(notes => (notes ?? []).map(item => item.id === note.id ? note : item));
        this.changing.set(false);
        this.editing.set(null);
        this.redacting.set(null);
        this.editedBody.reset();
        this.changed.emit();
      },
      error: err => {
        this.changing.set(false);
        this.editing.set(null);
        this.redacting.set(null);
        this.error.set(errorMessage(err));
      }
    });
  }
}
