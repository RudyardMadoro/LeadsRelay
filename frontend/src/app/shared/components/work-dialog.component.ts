import { AfterViewInit, Component, ElementRef, input, OnDestroy, output, viewChild } from '@angular/core';

@Component({
  selector: 'app-work-dialog',
  templateUrl: './work-dialog.component.html',
  styleUrl: './work-dialog.component.scss'
})
export class WorkDialogComponent implements AfterViewInit, OnDestroy {
  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private opener?: HTMLElement;
  readonly heading = input.required<string>();
  readonly busy = input(false);
  readonly dismissed = output<void>();

  ngAfterViewInit() {
    const dialog = this.dialog().nativeElement;
    const active = dialog.ownerDocument.activeElement;
    if (active instanceof HTMLElement) this.opener = active;
    dialog.showModal();
  }

  close(event: Event) {
    event.preventDefault();
    if (this.busy()) return;
    this.dialog().nativeElement.close();
    this.dismissed.emit();
  }

  ngOnDestroy() {
    const dialog = this.dialog().nativeElement;
    dialog.close();
    // Saving can remove the dialog before native close can return focus.
    if (this.opener?.isConnected && dialog.ownerDocument.activeElement === dialog.ownerDocument.body) {
      this.opener.focus({preventScroll: true});
    }
  }
}
