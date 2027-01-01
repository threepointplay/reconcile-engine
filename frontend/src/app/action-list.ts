import { Component, ElementRef, input, viewChild } from '@angular/core';

let sequence = 0;

@Component({
  selector: 'app-action-list',
  template: `
    <button
      #trigger
      type="button"
      class="button compact"
      [attr.popovertarget]="id"
      [attr.aria-label]="label()"
      (keydown.arrowdown)="expand($event)"
    >
      <ng-content select="[trigger]" />
    </button>
    <div
      #choices
      tabindex="-1"
      [id]="id"
      popover="auto"
      class="actions-pop"
      (toggle)="position()"
      (keydown)="navigate($event)"
      (focusout)="leave($event)"
      (click)="choose($event)"
      (window:resize)="close()"
    >
      <ng-content />
    </div>
  `,
})
export class ActionList {
  readonly id = 'actions-' + ++sequence;
  readonly label = input.required<string>();
  private readonly trigger = viewChild.required<ElementRef<HTMLButtonElement>>('trigger');
  private readonly choices = viewChild.required<ElementRef<HTMLElement>>('choices');

  expand(event: Event) {
    event.preventDefault();
    this.choices().nativeElement.showPopover();
  }

  position() {
    const box = this.choices().nativeElement;
    if (!box.matches(':popover-open')) return;
    const anchor = this.trigger().nativeElement.getBoundingClientRect();
    box.style.left = Math.max(8, anchor.right - box.offsetWidth) + 'px';
    box.style.top =
      (anchor.bottom + box.offsetHeight + 12 < innerHeight
        ? anchor.bottom + 6
        : Math.max(8, anchor.top - box.offsetHeight - 6)) + 'px';
    box.querySelector('button')?.focus();
  }

  navigate(event: KeyboardEvent) {
    if (!['ArrowDown', 'ArrowUp'].includes(event.key)) return;
    event.preventDefault();
    const items = Array.from(this.choices().nativeElement.querySelectorAll('button'));
    const next = items.indexOf(event.target as HTMLButtonElement) + (event.key === 'ArrowDown' ? 1 : -1);
    items[(next + items.length) % items.length].focus();
  }

  leave(event: FocusEvent) {
    if (event.relatedTarget && !this.choices().nativeElement.contains(event.relatedTarget as Node))
      this.close();
  }

  choose(event: MouseEvent) {
    if ((event.target as Element).closest('button')) this.close();
  }

  close() {
    this.choices().nativeElement.hidePopover();
  }
}
